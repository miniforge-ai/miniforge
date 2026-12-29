;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.worker-model.control-ledger
  "One durable authority ledger shared by gateways on the pinned backend.
   An update's durable fence keeps an unconfirmed replacement from becoming
   authority in another process."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.binding :as binding]))

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} PendingPublication
  (resume-pending! [ledger key entry]
    "Confirm an exact pending update under the publication lock.")
  (resume-unconfirmed-create! [ledger key entry]
    "Confirm only an exact pending creation, never an acknowledged entry.")
  (replace-pending-create! [ledger key entry]
    "Replace a never-acknowledged creation with a new fail-closed intent.")
  (replace-pending-update! [ledger key entry]
    "Replace an unresolved update with a withdrawal marker without admitting the pending value."))

(def ^{:stratum 0} worker-record-prefix :worker-model/worker-record)

(defprotocol ^{:stratum 0} WorkerRecordRecovery
  (recover-worker-record! [ledger key]
    "Recover an interrupted worker journal publication. The prior revision
     remains safe because launch requires an acknowledged intent first."))

(defprotocol ^{:stratum 0} ScopedEntries
  (entries-for [ledger prefix]
    "Read only matching authority publications, retaining row-level refusals."))

(defn- ^{:stratum 0} fence-key [key]
  (into [::publication] key))

(defn- ^{:stratum 0} unresolved []
  (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))

(defn- ^{:stratum 0} revision-conflict []
  (binding/refused :conflict :anomalies.worker-model/model-refused))

(defn- ^{:stratum 0} release-fence! [shared fence pending previous intent result]
  (let [receipt (if (anomaly/anomaly? result)
                  previous
                  (assoc intent :publication/committed-revision (:ledger/revision result)))
        cleared (store/write-entry! shared fence (:ledger/revision pending) receipt)]
    (cond
      (not (anomaly/anomaly? cleared)) result
      (anomaly/anomaly? result) cleared
      :else (assoc-in cleared [:anomaly/data :publication/committed-revision] (:ledger/revision result)))))

(defn- ^{:stratum 0} resume-value! [shared key intent entry]
  (anomaly/let-ok [current (store/read-entry shared key)]
    (let [revision (:ledger/revision current)
          base (:publication/revision intent)]
      (cond
        (= revision base) (store/write-entry! shared key base entry)
        (and (= revision (inc (or base 0)))
             (= (:publication/digest intent) (hash/content-hash (:ledger/entry current))))
        (anomaly/let-ok [_ (store/confirm-entry! shared key current)]
          {:ledger/revision revision})
        :else (binding/refused :unavailable :anomalies.worker-model/authority-unavailable)))))

(defn- ^{:stratum 0} replacement-base [intent current]
  (let [rev (:ledger/revision current)]
    (when (and intent (nil? (:publication/committed-revision intent))
               (nil? (:publication/revision intent))
               (or (nil? rev)
                   (and (= 1 rev) (= (:publication/digest intent) (hash/content-hash (:ledger/entry current))))))
      {:publication/revision rev})))

(defn- ^{:stratum 0} update-base [intent current]
  (let [base (:publication/revision intent)
        rev (:ledger/revision current)]
    (when (and (pos-int? base) (nil? (:publication/committed-revision intent))
               (or (= base rev)
                   (and (= (inc base) rev) (= (:publication/digest intent) (hash/content-hash (:ledger/entry current))))))
      {:publication/revision rev})))

(defn- ^{:stratum 0} receipt-matches? [receipt value]
  (= [(:publication/committed-revision receipt) (:publication/digest receipt)]
     [(:ledger/revision value) (hash/content-hash (:ledger/entry value))]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-publication-lock! [owner key run!]
  (grant/with-model-controls! owner
    #(grant/with-model-admission! owner [(effect/attempt-id (fence-key key) 0)]
       (fn [_] (run!)))))

(defn- ^{:stratum 1} read-acknowledged [shared key]
  (let [fence (fence-key key)]
    (anomaly/let-ok [before (store/read-entry shared fence)]
      (let [receipt (:ledger/entry before)
            committed (:publication/committed-revision receipt)]
        (if (and receipt (not committed))
          (unresolved)
          (anomaly/let-ok [_ (when committed (store/confirm-entry! shared fence before))
                           stored (store/read-entry shared key)
                           after (store/read-entry shared fence)]
            (if (and (= before after)
                     (if committed (receipt-matches? receipt stored) (nil? (:ledger/revision stored))))
              stored
              (unresolved))))))))

(defn- ^{:stratum 1} publish! [dir shared key revision entry]
  (let [fence (fence-key key)
        intent {:publication/revision revision :publication/digest (hash/content-hash entry)}]
    (anomaly/let-ok [before (store/read-entry @shared fence)]
      (let [retained (:ledger/entry before)
            committed (:publication/committed-revision retained)]
        (cond
          (and committed (= intent (dissoc retained :publication/committed-revision)))
          (anomaly/let-ok [_ (store/confirm-entry! @shared fence before)
                           actual (store/read-entry @shared key)]
            (if (receipt-matches? retained actual) {:ledger/revision committed} (unresolved)))
          (and committed (or (nil? revision) (and (integer? revision) (< revision committed))))
          (revision-conflict)
          (and retained (not committed) (not= intent retained))
          (unresolved)
          :else
          (let [recovering? (and retained (not committed))
                writer (if recovering? (ledger/file-ledger dir) @shared)]
            (anomaly/let-ok [pending (if recovering? (store/confirm-entry! writer fence before)
                                         (anomaly/let-ok [current (store/read-entry writer key)]
                                           (if (= revision (:ledger/revision current))
                                             (store/write-entry! writer fence (:ledger/revision before) intent)
                                             (revision-conflict))))]
              (let [result (if recovering? (resume-value! writer key intent entry)
                               (store/write-entry! writer key revision entry))]
                (if (and (anomaly/anomaly? result) (or recovering? (get-in result [:anomaly/data :ledger/undo])))
                  result
                  (let [published (release-fence! writer fence pending retained intent result)]
                    (when (and recovering? (not (anomaly/anomaly? published))) (reset! shared writer))
                    published))))))))))

(defn- ^{:stratum 1} recover-worker! [shared key]
  (let [fence-key (fence-key key)]
    (anomaly/let-ok [fence (store/read-entry shared fence-key)
                     current (store/read-entry shared key)]
      (let [intent (:ledger/entry fence)
            base (:publication/revision intent)
            revision (:ledger/revision current)]
        (if (and intent (nil? (:publication/committed-revision intent)))
          (cond
            (and (= revision (inc (or base 0))) (= (:publication/digest intent) (hash/content-hash (:ledger/entry current))))
            (anomaly/let-ok [_ (store/confirm-entry! shared key current)
                             _ (store/write-entry! shared fence-key (:ledger/revision fence)
                                                   (assoc intent :publication/committed-revision revision))]
              current)

            (= base revision)
            (let [receipt (when revision {:publication/revision (when (> revision 1) (dec revision))
                                          :publication/digest (hash/content-hash (:ledger/entry current))
                                          :publication/committed-revision revision})]
              (anomaly/let-ok [_ (when revision (store/confirm-entry! shared key current))
                               _ (store/write-entry! shared fence-key (:ledger/revision fence) receipt)]
                current))

            :else (unresolved))
          (if (if intent (receipt-matches? intent current) (nil? revision))
            (anomaly/let-ok [_ (when intent (store/confirm-entry! shared fence-key fence))] current)
            (unresolved)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} open
  ([owner] (open owner (grant/model-control-directory owner)))
  ([owner dir]
   (let [shared (atom (ledger/file-ledger dir))
         replace! (fn [key entry recover-base]
                    (with-publication-lock! owner key
                      (fn []
                        (let [reopened (atom (ledger/file-ledger dir))
                              fence-key (fence-key key)]
                          (anomaly/let-ok [fence (store/read-entry @reopened fence-key)
                                           current (store/read-entry @reopened key)]
                            (when-let [base (recover-base (:ledger/entry fence) current)]
                              (let [intent (assoc base :publication/digest (hash/content-hash entry))]
                                (anomaly/let-ok [_ (store/write-entry! @reopened fence-key (:ledger/revision fence) intent)
                                                 done (publish! dir reopened key (:publication/revision base) entry)]
                                  (reset! shared @reopened)
                                  done))))))))]
     (reify store/LedgerStore
       (read-entry [_ key]
         (grant/with-model-controls! owner #(read-acknowledged @shared key)))
       (write-entry! [_ key revision entry]
         (with-publication-lock! owner key
           (fn []
             (let [before @shared
                   result (publish! dir shared key revision entry)]
              ;; A peer may recover the shared fence while the file ledger's
              ;; local refusal would otherwise last until process restart.
               (when (get-in result [:anomaly/data :ledger/undo])
                 (compare-and-set! shared before (ledger/file-ledger dir)))
               result))))
       (entries [_]
         (grant/with-model-controls! owner
           #(anomaly/let-ok [records (store/entries @shared)]
              (let [keys (remove (fn [key] (= ::publication (first key))) (map :ledger/key records))
                    checked (mapv (fn [key] (anomaly/let-ok [row (read-acknowledged @shared key)]
                                              (assoc row :ledger/key key))) keys)]
                (or (some (fn [row] (when (anomaly/anomaly? row) row)) checked) checked)))))
       store/WriteProbe
       (probe-write! [_ key]
         (with-publication-lock! owner key
           (fn []
             (let [reopened (atom (ledger/file-ledger dir))
                   before (read-acknowledged @reopened key)]
               (if (anomaly/anomaly? before)
                 (anomaly/let-ok [fence (store/read-entry @reopened (fence-key key))]
                   (let [intent (:ledger/entry fence)]
                     (and (= (:publication/digest intent) (hash/content-hash {}))
                          (integer? (:ledger/revision (publish! dir reopened key (:publication/revision intent) {}))))))
                 (let [written (publish! dir reopened key (:ledger/revision before) {})]
                   (and (integer? (:ledger/revision written))
                        (> (:ledger/revision written) (or (:ledger/revision before) 0)))))))))
       ScopedEntries
       (entries-for [_ prefix]
         (grant/with-model-controls! owner
           (fn []
             (let [reader (ledger/file-ledger dir)]
               (anomaly/let-ok [rows (store/entries reader)]
                 (let [keys (into #{} (comp (map :ledger/key)
                                            (map #(if (= ::publication (first %)) (subvec % 1) %))
                                            (filter #(= prefix (first %)))) rows)]
                   (mapv (fn [key]
                           (let [row (read-acknowledged reader key)]
                             (if (anomaly/anomaly? row)
                               {:ledger/key key :ledger/anomaly row}
                               (assoc row :ledger/key key)))) keys)))))))
       WorkerRecordRecovery
       (recover-worker-record! [_ key]
         (if (= worker-record-prefix (first key))
           (with-publication-lock! owner key
             (fn []
               (let [reader (ledger/file-ledger dir)]
                 (anomaly/let-ok [recovered (recover-worker! reader key)]
                   (reset! shared reader)
                   recovered))))
           (unresolved)))
       PendingPublication
       (resume-pending! [_ key entry]
         (with-publication-lock! owner key
           (fn []
             (let [reopened (atom (ledger/file-ledger dir))]
               (anomaly/let-ok [fence (store/read-entry @reopened (fence-key key))]
                 (when-let [intent (:ledger/entry fence)]
                   (when (= (:publication/digest intent) (hash/content-hash entry))
                     (anomaly/let-ok [done (publish! dir reopened key (:publication/revision intent) entry)]
                       (reset! shared @reopened)
                       done))))))))
       (resume-unconfirmed-create! [_ key entry]
         (with-publication-lock! owner key
           (fn []
             (let [reopened (atom (ledger/file-ledger dir))]
               (anomaly/let-ok [fence (store/read-entry @reopened (fence-key key))]
                 (let [intent (:ledger/entry fence)]
                   (when (and intent (nil? (:publication/revision intent))
                              (nil? (:publication/committed-revision intent))
                              (= (:publication/digest intent) (hash/content-hash entry)))
                     (anomaly/let-ok [done (publish! dir reopened key nil entry)]
                       (reset! shared @reopened)
                       done))))))))
       (replace-pending-create! [_ key entry]
         (replace! key entry replacement-base))
       (replace-pending-update! [_ key entry]
         (replace! key entry update-base))))))

(comment ::shared-model-authority)
