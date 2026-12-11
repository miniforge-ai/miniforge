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
(ns ai.miniforge.agent-environment.history-transfer-controller-test
  "Controllers over a restored journal history, and the lease placement check
   agent-environment gives history restore. The store's own tests are in
   ledger-store."
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.ledger-faults :as faults]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} temp-dir
  []
  (str (.toFile (Files/createTempDirectory "history-transfer-test" (into-array FileAttribute [])))))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} refused-at
  "The detail, key and revision a restore refusal names."
  [result]
  ((juxt :ledger-export/detail :ledger/key :ledger/revision) (:anomaly/data result)))

(def ^{:stratum 0} first-key [:tenant-a :run :task])

(def ^{:stratum 0} second-key [:tenant-b :run :task])

(defn- ^{:stratum 0} keyed-entry
  "Revision `n`'s entry for key `k`, whose request names `k`."
  [[tenant run task] n]
  {:entry/request {:environment/tenant-id tenant :environment/run-id run :environment/task-id task}
   :entry/count n})

(defn- ^{:stratum 0} journal-world
  "A world over a counted fake provider with a journal ledger under `dir`."
  [dir]
  (let [calls (atom {})]
    (assoc (fx/world (faults/counting (env/fake-provider) calls (atom {})) :isolation/shared-kernel (env/journal-ledger dir))
           :calls calls)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} export-path [] (str (io/file (temp-dir) "history-export.edn")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-controller-over-a-restored-history-serves-the-same-lease
  (let [source (temp-dir)
        w (journal-world source)
        req (fx/request w (:a w))
        acquired (fx/acquire w (:a w) req)
        lease (:environment/lease acquired)
        file (export-path)
        target (temp-dir)]
    (env/export-ledger-history! source file)
    (env/restore-ledger-history! target file)
    (let [c (faults/controller-over w (env/journal-ledger target))]
      (is (zero? (:exec/exit (env/exec! c (:a w) lease fx/probe-command))))
      (is (= :anomalies.agent-environment/forged-tenant (reason (env/exec! c (:b w) lease fx/probe-command))))
      (is (= acquired (faults/reacquire w c req)))
      (is (= 1 (:provision! @(:calls w)))))))

(deftest ^{:stratum 2} test-an-entry-filed-under-another-key-exports-but-does-not-restore
  (let [source (temp-dir)
        file (export-path)]
    (store/write-entry! (env/journal-ledger source) first-key nil (keyed-entry second-key 0))
    (is (= 1 (:ledger-history/records (env/export-ledger-history! source file))))
    (is (= [:ledger-export/misplaced-entry first-key 1] (refused-at (env/restore-ledger-history! (temp-dir) file))))))
