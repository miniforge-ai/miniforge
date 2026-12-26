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
(ns ai.miniforge.sandbox-lifecycle.recording-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.cursor :as cursor]
   [ai.miniforge.sandbox-lifecycle.cursor-test :refer [context]]
   [ai.miniforge.sandbox-lifecycle.fixtures :as obs]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.replay :as replay]
   [ai.miniforge.sandbox-lifecycle.window-test :as fixture]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} with-log [f]
  (let [root (.toFile (Files/createTempDirectory "audit-sandbox-" (make-array FileAttribute 0)))]
    (try
      (let [open #(ledger/file-ledger (str root))
            pin (store/store-identity! (open) true)
            custody (signing/memory-custody)]
        (f #(ledger/pin-store (open) pin) custody))
      (finally (doseq [file (reverse (file-seq root))] (Files/delete (.toPath file)))))))

(defn ^{:stratum 0} failing [db write]
  (reify
    store/LedgerStore
    (entries [_] (store/entries db))
    (read-entry [_ k] (store/read-entry db k))
    (write-entry! [_ k revision entry] (write #(store/write-entry! db k revision entry)))
    store/ReplaceEntry
    (replace-entry! [_ k row entry] (write #(store/replace-entry! db k row entry)))
    store/ConfirmEntry
    (confirm-entry! [_ k row] (store/confirm-entry! db k row))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} restart-after-write-failure
  (with-log
    (fn [open custody]
      (let [stream (:stream context)
            refused (anomaly/anomaly :unavailable "Offline" {})
            blocked #(failing (open) (constantly refused))
            lost #(failing (open) (fn [proceed] (proceed) refused))
            read! #(audit/load! (open) custody stream)
            request (obs/sample "sandbox.requested")
            denied (assoc (obs/sample "sandbox.decided") "eventId" (str (random-uuid)) "position" 2)
            start #(audit/save! % custody stream store/absent request {:state "admitted"})]
        (is (= refused (start (blocked))))
        (is (= store/absent (read!)))
        (is (= refused (start (lost))))
        (let [row (read!)
              next! #(audit/save! % custody stream row denied {:state "failed"})
              prior (get-in row [:ledger/entry :state])
              snap (replay/snapshot custody context prior {:state "admitted"} fixture/allow)]
          (is (= 1 (:position snap)))
          (is (= refused (next! (blocked))))
          (is (= row (read!)))
          (is (= refused (next! (lost))))
          (is (anomaly/anomaly? (next! (open))))
          (let [latest (read!)
                {:keys [state projection]} (:ledger/entry latest)]
            (is (= {:state "failed"} projection))
            (is (= 2 (:high state)))
            (is (= [denied] (:events (replay/page custody context state (:cursor snap) fixture/allow))))
            (is (anomaly/anomaly? (audit/load! (open) (signing/memory-custody) stream)))
            (is (anomaly/anomaly? (audit/save! (open) custody stream latest denied {:state "ready"})))
            (is (= {:ledger/revision 2} (audit/save! (open) custody stream latest denied projection)))
            (is (= latest (read!)))))))))

(deftest ^{:stratum 1} retained-watermark-survives-reopen
  (with-log
    (fn [open custody]
      (let [scope fixture/scope
            load! #(audit/load! (open) custody scope)
            expire! #(audit/expire! (open) custody scope %1 fixture/expiry %2)
            key [:sandbox/replay-v1 (get scope "tenantId") (get scope "operationId") "1.0"]]
        (doseq [event fixture/history]
          (is (pos-int? (:ledger/revision (audit/save! (open) custody scope (load!) event {:state "failed"})))))
        (let [row (load!)
              state (get-in row [:ledger/entry :state])
              snap (replay/snapshot custody context state {:state "failed"} fixture/allow)
              older (cursor/issue custody context 4)]
          (is (= {:ledger/revision 5} (expire! row (assoc fixture/release :hold? true))))
          (is (= {:ledger/revision 6} (expire! row fixture/release)))
          (is (anomaly/anomaly? (expire! row fixture/release)))
          (let [swept (load!)
                remaining (get-in swept [:ledger/entry :state])
                next-event (fixture/next-event 6)]
            (is (= [] (:events remaining)))
            (is (= {:expired 6} (replay/page custody context remaining older fixture/allow)))
            (is (= [] (:events (replay/page custody context remaining (:cursor snap) fixture/allow))))
            (is (= {:ledger/revision 7} (audit/save! (open) custody scope swept next-event {:state "failed"})))
            (let [latest (load!)
                  head (:ledger/entry latest)]
              (is (= [next-event] (:events (replay/page custody context (:state head) (:cursor snap) fixture/allow))))
              (is (= {:ledger/revision 8}
                     (store/write-entry! (open) key 7 (assoc-in head [:projection :state] "ready"))))
              (is (anomaly/anomaly? (load!))))))))))

(deftest ^{:stratum 1} bind-the-current-target
  (with-log
    (fn [open custody]
      (let [scope fixture/scope
            read! #(audit/load! (open) custody scope)
            save! #(audit/save! (open) custody scope (read!) %1 %2)
            item (fixture/next-event 1)
            state {:state "ready" :environmentId "target"}]
        (is (anomaly/anomaly? (save! item state)))
        (is (= store/absent (read!)))
        (is (= {:ledger/revision 1} (save! (assoc item "environmentId" "target") state)))
        (doseq [other [nil "elsewhere"]]
          (let [event (cond-> (fixture/next-event 2) other (assoc "environmentId" other))
                projection (cond-> {:state "failed"} other (assoc :environmentId other))]
            (is (anomaly/anomaly? (save! event projection)))
            (is (= 1 (:ledger/revision (read!))))))))))

(deftest ^{:stratum 1} reject-a-different-confirmation
  (with-log
    (fn [open custody]
      (let [db (open)
            scope fixture/scope
            bad (reify
                  store/LedgerStore
                  (read-entry [_ k] (store/read-entry db k))
                  (write-entry! [_ _ _ _] nil)
                  (entries [_] [])
                  store/ConfirmEntry
                  (confirm-entry! [_ _ row] (assoc-in row [:ledger/entry :projection :state] "changed")))]
        (is (= {:ledger/revision 1} (audit/save! db custody scope store/absent (fixture/next-event 1) {:state "admitted"})))
        (is (anomaly/anomaly? (audit/load! bad custody scope)))))))

(deftest ^{:stratum 1} reject-noncanonical-records
  (doseq [edit [#(update % :signature :signature/value)
                #(assoc % :signature (sorted-map "value" "invalid"))
                #(assoc % :state (sorted-map "scope" "other"))
                #(assoc % :projection (sorted-map "state" "ready"))
                #(assoc % :extra true)]]
    (with-log
      (fn [open custody]
        (let [db (open)
              scope fixture/scope
              key [:sandbox/replay-v1 (get scope "tenantId") (get scope "operationId") "1.0"]
              _ (audit/save! db custody scope store/absent (fixture/next-event 1) {:state "admitted"})
              wrapper (reify store/LedgerStore
                        (read-entry [_ k] (update (store/read-entry db k) :ledger/entry edit))
                        (write-entry! [_ _ _ _] nil)
                        (entries [_] [])
                        store/ConfirmEntry
                        (confirm-entry! [_ _ row] row))]
          (is (= 1 (:ledger/revision (store/read-entry db key))))
          (is (anomaly/anomaly? (audit/load! wrapper custody scope))))))))

(deftest ^{:stratum 1} retry-before-allocation-after-target-binding
  (with-log
    (fn [open custody]
      (let [scope fixture/scope
            read! #(audit/load! (open) custody scope)
            write! #(audit/save! (open) custody scope (read!) %1 %2)
            request (obs/sample "sandbox.requested")
            admitted {:state "admitted"}
            target {:state "failed" :environmentId "target"}
            allocated (assoc (fixture/next-event 2) "environmentId" "target")]
        (is (= {:ledger/revision 1} (write! request admitted)))
        (is (= {:ledger/revision 2} (write! allocated target)))
        (let [current (read!)]
          (is (= {:ledger/revision 2} (write! request target)))
          (is (anomaly/anomaly? (write! request admitted)))
          (is (anomaly/anomaly? (write! (assoc request "producer" "other") target)))
          (is (= current (read!))))))))
