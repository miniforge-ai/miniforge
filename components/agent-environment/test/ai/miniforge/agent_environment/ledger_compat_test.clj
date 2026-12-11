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
(ns ai.miniforge.agent-environment.ledger-compat-test
  "The ledger port moved to ledger-store. Code written against
   `agent-environment.interface.ledger` still implements and calls the one
   protocol, the stores refuse with the anomalies agent-environment gave,
   and export and restore still apply the lease placement check."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.ledger :as compat]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as stores]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} k [:tenant-a :run :task])

(def ^{:stratum 0} other-key [:tenant-b :run :task])

(defrecord ^{:stratum 0} RecordStore []
  compat/LedgerStore
  (read-entry [_ _] {:ledger/entry :record :ledger/revision 1})
  (write-entry! [_ _ _ _] {:ledger/revision 2})
  (entries [_] []))

(deftype ^{:stratum 0} ExtendedStore [])

(defn- ^{:stratum 0} export-path
  []
  (str (.resolve (Files/createTempDirectory "ledger-compat-test" (into-array FileAttribute [])) "export.edn")))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} same-refusal
  "The parts of anomaly `a` two refusals for one reason share."
  [a]
  (select-keys a [:anomaly/type :anomaly/subtype :anomaly/message]))

(defn- ^{:stratum 0} keyed-entry
  "An entry whose request names key `k`."
  [[tenant run task]]
  {:entry/request {:environment/tenant-id tenant :environment/run-id run :environment/task-id task}})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} export-refusal
  "The reason and detail of exporting store `s`."
  [s]
  (let [result (env/export-ledger! s (export-path))]
    [(reason result) (get-in result [:anomaly/data :ledger/detail])]))

(defn- ^{:stratum 1} holding
  "A memory ledger holding `entry` under `k`."
  [entry]
  (doto (env/memory-ledger) (store/write-entry! k nil entry)))

(deftest ^{:stratum 1} test-the-compatibility-name-is-the-one-protocol
  (let [reified (reify compat/LedgerStore
                  (read-entry [_ _] {:ledger/entry :reified :ledger/revision 1})
                  (write-entry! [_ _ _ _] {:ledger/revision 2})
                  (entries [_] []))]
    (doseq [[s expected] [[reified :reified] [(->RecordStore) :record] [(->ExtendedStore) :extended]]]
      (testing (str expected)
        (is (satisfies? compat/LedgerStore s))
        (is (satisfies? store/LedgerStore s))
        (is (= expected (:ledger/entry (store/read-entry s k)) (:ledger/entry (compat/read-entry s k))))
        (is (= {:ledger/revision 2} (compat/write-entry! s k 1 nil)))
        (is (= [] (compat/entries s)))))
    (is (extends? compat/LedgerStore ExtendedStore))
    (is (= store/LedgerStore compat/LedgerStore))
    (is (= store/absent compat/absent))
    (testing "given a ledger-store store → the compatibility functions reach it"
      (let [s (env/memory-ledger)]
        (is (satisfies? compat/LedgerStore s))
        (is (= {:ledger/revision 1} (compat/write-entry! s k nil {:n 1})))
        (is (= {:ledger/entry {:n 1} :ledger/revision 1} (compat/read-entry s k)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-stores-refuse-as-agent-environment-did
  (let [s (doto (stores/memory-ledger) (store/write-entry! k nil {:n 1}))
        unreadable (export-path)]
    (doseq [result [(stores/file-ledger "")
                    (store/write-entry! s k nil {:n 2})
                    (stores/store-failure (anomaly/anomaly :fault "disk" {}) k)
                    (env/restore-ledger! (env/memory-ledger) unreadable)]]
      (is (= (same-refusal (refusal/reason-anomaly (reason result) {})) (same-refusal result))))
    (testing "given a store holding another entry → the restore conflict agent-environment gave"
      (let [file (export-path)]
        (env/export-ledger! (holding (keyed-entry k)) file)
        (let [result (env/restore-ledger! (holding (assoc (keyed-entry k) :n 2)) file)]
          (is (= :anomalies.agent-environment/ledger-restore-conflict (reason result)))
          (is (= (same-refusal (refusal/reason-anomaly (reason result) {})) (same-refusal result))))))))

(deftest ^{:stratum 2} test-export-applies-the-lease-placement-check
  (is (= 1 (:ledger-export/count (env/export-ledger! (holding (keyed-entry k)) (export-path)))))
  (testing "given an entry whose request names another key → not exported"
    (is (= [:anomalies.agent-environment/ledger-unavailable :ledger/misplaced-entry]
           (export-refusal (holding (keyed-entry other-key))))))
  (testing "given an entry whose lease names another key → not exported"
    (is (= [:anomalies.agent-environment/ledger-unavailable :ledger/misplaced-entry]
           (export-refusal (holding (assoc-in (keyed-entry k) [:entry/environment :environment/lease]
                                              {:lease/tenant-id :tenant-b :lease/run-id :run :lease/task-id :task})))))))

(extend-protocol compat/LedgerStore
  ExtendedStore
  (read-entry [_ _] {:ledger/entry :extended :ledger/revision 1})
  (write-entry! [_ _ _ _] {:ledger/revision 2})
  (entries [_] []))
