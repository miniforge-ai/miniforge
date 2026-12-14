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
(ns ai.miniforge.agent-environment.journal-ledger-controller-test
  "Controllers over a journal ledger. The store's own tests are in ledger-store."
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.ledger-faults :as faults]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} k
  [#uuid "00000000-0000-0000-0000-00000000000a"
   #uuid "00000000-0000-0000-0000-00000000000b"
   #uuid "00000000-0000-0000-0000-00000000000c"])

(def ^{:stratum 0} bumps
  "Changes each of two racing stores makes to one key."
  20)

(defn- ^{:stratum 0} temp-dir
  []
  (str (.toFile (Files/createTempDirectory "journal-test" (into-array FileAttribute [])))))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} bump [existing] (update existing :count (fnil inc 0)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bumped!
  "`bumps` changes of `k` through `s`, each the change or `ledger/change!`'s conflict."
  [s]
  (vec (repeatedly bumps #(ledger/change! s k bump))))

(deftest ^{:stratum 1} test-a-controller-over-the-journal-keeps-each-decision
  (let [dir (temp-dir)
        w (fx/world (env/fake-provider) :isolation/shared-kernel (env/journal-ledger dir))
        lease (:environment/lease (fx/acquire w (:a w) (fx/request w (:a w))))
        _ (env/exec! (:c w) (:a w) lease fx/probe-command)
        _ (env/release! (:c w) (:a w) lease)
        [{lease-key :ledger/key current :ledger/entry}] (store/entries (env/journal-ledger dir))
        records (env/ledger-history dir lease-key)
        states (mapv (comp :entry/state :ledger/entry) records)]
    (is (= (range 1 (inc (count records))) (map :ledger/revision records)))
    (is (= [:state/provisioning :state/released] ((juxt first peek) states)))
    (is (= current (:ledger/entry (peek records))))
    (testing "given the exec → its admission was recorded, and cleared by the end"
      (is (some (comp seq :entry/admissions :ledger/entry) records))
      (is (empty? (:entry/admissions current))))
    (testing "given a restart → a fresh controller reads the same released lease"
      (is (= :anomalies.agent-environment/environment-released
             (reason (env/readiness (faults/controller-over w (env/journal-ledger dir)) (:a w) lease)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-racing-stores-lose-no-write
  (let [dir (temp-dir)
        stores (mapv env/journal-ledger [dir (str dir "/.")])
        results (into [] (mapcat deref) (mapv #(future (bumped! %)) stores))
        landed (count (remove anomaly/anomaly? results))]
    (is (every? #{:anomalies.agent-environment/ledger-conflict} (keep reason results)))
    (is (= {:ledger/entry {:count landed} :ledger/revision landed} (store/read-entry (env/journal-ledger dir) k)))
    (is (= (range 1 (inc landed)) (map :ledger/revision (env/ledger-history dir k))))))
