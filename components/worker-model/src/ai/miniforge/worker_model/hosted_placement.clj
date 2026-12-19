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
(ns ai.miniforge.worker-model.hosted-placement
  "Immutable placement cleanup evidence, ordered before acquisition and launch."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.worker-model.control-ledger :as control]
   [ai.miniforge.worker-model.workload-credential :as credential]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} prefix :worker-model/placement)

(defn- ^{:stratum 0} placement-intent [acting request attempt config spend-id]
  (let [id (hash/content-hash [request attempt config spend-id])]
    {:placement/acting acting :placement/request (assoc request :environment/placement-id id)
     :placement/attempt attempt :placement/config-digest (hash/content-hash config)
     :placement/grant-id spend-id}))

(defn- ^{:stratum 0} renewal-id [row]
  (when (= :renewal (nth (:ledger/key row) 2 nil))
    (get-in row [:ledger/entry :placement/credential-id])))

(defn- ^{:stratum 0} phase-key [prefix id phase]
  (into [prefix id] (if (vector? phase) phase [phase])))

(defn- ^{:stratum 0} renewal-slots! [authority-ledger id close-slot!]
  ;; Slots are contiguous under the placement lock. A pending, unacknowledged
  ;; reservation cannot have issued a bearer, and is abandoned before advancing.
  (loop [slot 1 ids #{}]
    (anomaly/let-ok [entry (close-slot! authority-ledger id [:renewal slot] {:placement/no-credential? true})]
      (if entry
        (recur (inc slot) (cond-> ids (:placement/credential-id entry) (conj (:placement/credential-id entry))))
        {:next-slot slot :ids ids}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} placement-row [[id rows]]
  (let [acknowledged (into {} (map (juxt #(peek (:ledger/key %)) :ledger/entry)) (remove :ledger/anomaly rows))
        unresolved (into #{} (map #(peek (:ledger/key %))) (filter :ledger/anomaly rows))]
    (cond-> (merge {:placement/id id :placement/state :pending}
                   (:intent acknowledged) (:lease acknowledged) (:credential acknowledged)
                   (:closing acknowledged) (:outcome acknowledged) (:settled acknowledged))
      (seq unresolved) (assoc :placement/unresolved unresolved)
      (some renewal-id rows) (assoc :placement/renewal-ids (into #{} (keep renewal-id) rows)))))

(defn- ^{:stratum 1} with-placement! [options id f]
  (grant/with-model-admission! (:authority-store options) [(effect/attempt-id [prefix id] 0)]
    (fn [_] (f))))

(defn- ^{:stratum 1} phase-entry [authority-ledger id phase]
  (anomaly/let-ok [stored (ledger/read-entry authority-ledger (phase-key prefix id phase))]
    (:ledger/entry stored)))

(defn- ^{:stratum 1} publish! [authority-ledger id phase entry]
  (let [key (phase-key prefix id phase)
        write! (ledger/write-entry! authority-ledger key nil entry)]
    (if (anomaly/anomaly? write!)
      (or (control/resume-pending! authority-ledger key entry) write!)
      write!)))

(defn- ^{:stratum 1} close-unconfirmed [authority-ledger id phase marker]
  (let [key (phase-key prefix id phase)
        result (ledger/read-entry authority-ledger key)]
    (if (anomaly/anomaly? result)
      (let [replaced (or (control/resume-pending! authority-ledger key marker)
                         (control/replace-pending-create! authority-ledger key marker))]
        (if (:ledger/revision replaced) marker result))
      (:ledger/entry result))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} pending [{:keys [authority-ledger]}]
  (anomaly/let-ok [rows (control/entries-for authority-ledger prefix)]
    (into [] (comp (map placement-row) (remove #(= :settled (:placement/state %))))
          (group-by #(second (:ledger/key %)) rows))))

(defn ^{:stratum 2} for-run [{:keys [authority-ledger]} run-id attempt]
  (anomaly/let-ok [rows (control/entries-for authority-ledger prefix)]
    (let [placements (map placement-row (group-by #(second (:ledger/key %)) rows))
          current (filter #(= run-id (get-in % [:placement/request :environment/run-id])) placements)
          exact (filterv #(= attempt (:placement/attempt %)) current)]
      (cond
        (some #(and (not= :settled (:placement/state %))
                    (not= attempt (:placement/attempt %))) current)
        (credential/denied)
        ;; An acknowledged target is safe to reconcile. A new dispatch needs
        ;; the original plan to resolve the exact identity of any unknown intent.
        (seq exact) exact
        (some #(contains? (:placement/unresolved %) :intent) placements)
        {:placement/lookup-required? true}
        :else []))))

(defn ^{:stratum 2} reconcile-intent! [{:keys [authority-ledger] :as options} acting request attempt config spend-id]
  (let [intent (placement-intent acting request attempt config spend-id)
        id (get-in intent [:placement/request :environment/placement-id])
        key [prefix id :intent]]
    (with-placement! options id
      #(let [existing (ledger/read-entry authority-ledger key)
             recovered (if (anomaly/anomaly? existing)
                         (or (control/resume-unconfirmed-create! authority-ledger key intent)
                             (control/resume-pending! authority-ledger key intent))
                         existing)
             confirmed (if (:ledger/revision recovered) (ledger/read-entry authority-ledger key) recovered)]
         (cond
           (= intent (:ledger/entry confirmed)) {:placement/id id :placement/request (:placement/request intent)}
           (and (map? existing) (not (anomaly/anomaly? existing)) (nil? (:ledger/revision existing)))
           {:placement/absent? true}
           :else (credential/denied))))))

(defn ^{:stratum 2} reconcile-outcome! [{:keys [authority-ledger] :as options} id]
  (with-placement! options id
    #(let [key [prefix id :outcome]
           existing (ledger/read-entry authority-ledger key)]
       (if (anomaly/anomaly? existing)
         ;; The publication fence accepts only the matching digest, so each
         ;; finite candidate either restores the original value or is refused.
         (some (fn [outcome]
                 (when (:ledger/revision (control/resume-pending! authority-ledger key {:placement/outcome outcome}))
                   outcome))
               [:completed :cancelled :failed])
         (get-in existing [:ledger/entry :placement/outcome])))))

(defn ^{:stratum 2} record-outcome! [{:keys [authority-ledger] :as options} id outcome]
  (when (#{:completed :failed :cancelled} outcome)
    (with-placement! options id
      #(let [entry {:placement/outcome outcome}]
         (anomaly/let-ok [intent (phase-entry authority-ledger id :intent)
                          state (phase-entry authority-ledger id :settled)]
           (let [existing (phase-entry authority-ledger id :outcome)
                 written (cond
                           (= existing entry) true
                           (or (nil? intent) state) (credential/denied)
                           (anomaly/anomaly? existing) (control/resume-pending! authority-ledger (phase-key prefix id :outcome) entry)
                           existing (credential/denied)
                           :else (publish! authority-ledger id :outcome entry))]
             (or (true? written) (when (:ledger/revision written) true) written)))))))

(defn ^{:stratum 2} begin! [{:keys [authority-ledger] :as options} acting request attempt config spend-id]
  (let [intent (placement-intent acting request attempt config spend-id)
        placed-request (:placement/request intent)
        id (:environment/placement-id placed-request)]
    (with-placement! options id
      #(let [key [prefix id :intent]
             existing (ledger/read-entry authority-ledger key)
             result (cond
                      (anomaly/anomaly? existing) (or (control/resume-unconfirmed-create! authority-ledger key intent) existing)
                      (:ledger/revision existing) (credential/denied)
                      :else (publish! authority-ledger id :intent intent))]
         (anomaly/let-ok [confirmed result]
           (when (:ledger/revision confirmed) {:placement/id id :placement/request placed-request}))))))

(defn ^{:stratum 2} record-lease! [{:keys [authority-ledger]} id lease binding]
  (anomaly/let-ok [intent (phase-entry authority-ledger id :intent)]
    (if (and intent
             (= ((juxt :environment/tenant-id :environment/principal-id :environment/run-id :environment/task-id)
                 (:placement/request intent))
                ((juxt :worker/tenant-id :worker/principal-id :worker/run-id :worker/task-id) binding))
             (= (:placement/attempt intent) (:worker/attempt binding))
             (= (:placement/grant-id intent) (:worker/grant-id binding))
             (= (:placement/config-digest intent) (:worker/config-digest binding))
             (= lease (credential/lease-for binding)))
      (publish! authority-ledger id :lease {:placement/lease lease :placement/binding binding})
      (credential/denied))))

(defn ^{:stratum 2} reserve-credential!
  [{:keys [authority-ledger] :as options} id acting binding credential-id renew?]
  (with-placement! options id
    #(anomaly/let-ok [intent (phase-entry authority-ledger id :intent)
                      attached (phase-entry authority-ledger id :lease)
                      closing (phase-entry authority-ledger id :closing)]
       (if (and (nil? closing) (= acting (:placement/acting intent))
                (= binding (:placement/binding attached))
                (string? credential-id) (re-matches #"[0-9a-f]{64}" credential-id))
         (anomaly/let-ok [first-credential (when renew? (close-unconfirmed authority-ledger id :credential {:placement/no-credential? true}))
                          slots (when first-credential (renewal-slots! authority-ledger id close-unconfirmed))]
           (publish! authority-ledger id (if first-credential [:renewal (:next-slot slots)] :credential)
                     {:placement/binding binding :placement/credential-id credential-id}))
         (credential/denied)))))

(defn ^{:stratum 2} retained-credential?
  [{:keys [authority-ledger] :as options} id binding digest]
  (with-placement! options id
    #(anomaly/let-ok [closing (phase-entry authority-ledger id :closing)
                      attached (phase-entry authority-ledger id :lease)]
       (when (and (nil? closing) (= binding (:placement/binding attached)))
         (anomaly/let-ok [initial (phase-entry authority-ledger id :credential)
                          slots (when (not= digest (:placement/credential-id initial))
                                  (renewal-slots! authority-ledger id close-unconfirmed))]
           (or (= digest (:placement/credential-id initial)) (contains? (:ids slots) digest)))))))

(defn ^{:stratum 2} with-worker-record!
  "Serialize one placement's worker operations across hosts. An acknowledged
   record is published before a launch or session result can be returned."
  [{:keys [authority-ledger authority-store]} id binding run!]
  (grant/with-model-admission! authority-store [(effect/attempt-id [control/worker-record-prefix id] 0)]
    (fn [current?]
      (anomaly/let-ok [attached (phase-entry authority-ledger id :lease)
                       closing (phase-entry authority-ledger id :closing)]
        (if (and (= binding (:placement/binding attached)) (nil? closing))
          (let [key [control/worker-record-prefix id]
                stored (ledger/read-entry authority-ledger key)]
            (anomaly/let-ok [row (if (anomaly/anomaly? stored) (control/recover-worker-record! authority-ledger key) stored)]
              (let [revision (volatile! (:ledger/revision row))
                    persist! (fn [record]
                               (if (current?)
                                 (let [result (ledger/write-entry! authority-ledger key @revision record)
                                       confirmed (if (anomaly/anomaly? result)
                                                   (or (control/resume-pending! authority-ledger key record) result) result)]
                                   (if (:ledger/revision confirmed)
                                     (do (vreset! revision (:ledger/revision confirmed)) true)
                                     confirmed))
                                 (credential/denied)))]
                (run! (:ledger/entry row) persist!))))
          (credential/denied))))))

(defn ^{:stratum 2} close! [{:keys [authority-ledger] :as options} id]
  (with-placement! options id
    #(anomaly/let-ok [intent (close-unconfirmed authority-ledger id :intent {:placement/no-acquisition? true})]
       (if intent
         (anomaly/let-ok [_ (publish! authority-ledger id :closing {:placement/closing? true})
                          credential (close-unconfirmed authority-ledger id :credential {:placement/no-credential? true})
                          slots (renewal-slots! authority-ledger id close-unconfirmed)]
           (let [renewals (:ids slots)]
             (cond-> (merge (select-keys intent [:placement/no-acquisition?])
                            (select-keys credential [:placement/credential-id]))
               (seq renewals) (assoc :placement/renewal-ids renewals))))
         (credential/denied)))))

(defn ^{:stratum 2} finish! [{:keys [authority-ledger] :as options} id]
  (with-placement! options id
    #(anomaly/let-ok [closing (phase-entry authority-ledger id :closing)]
       (if closing
         (publish! authority-ledger id :settled {:placement/state :settled})
         (credential/denied)))))
