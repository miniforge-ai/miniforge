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
(ns ai.miniforge.agent-environment.artifacts-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.ledger :as store]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger-faults :as faults :refer [outage-world]]
   [ai.miniforge.agent-environment.schema :as schema]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} log-path
  "A file the tests write into an environment and copy out."
  "/work/run.log")

(def ^{:stratum 0} report-path
  "A second such file, so references show their order."
  "/work/report.txt")

(def ^{:stratum 0} missing-path
  "A path no test writes, so copying it out fails."
  "/work/missing.txt")

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} export-path
  []
  (str (io/file (str (Files/createTempDirectory "artifacts-test" (into-array FileAttribute []))) "ledger-export.edn")))

(defn- ^{:stratum 0} released-under!
  "Release `k`'s entry in `w`'s ledger as a rival controller would, so the
   owner's next record finds it gone."
  [w k]
  (let [{:ledger/keys [entry revision]} (store/read-entry (:inner w) k)]
    (store/write-entry! (:inner w) k revision (assoc entry :entry/state :state/released))))

(defn- ^{:stratum 0} past-expiry [w] (constantly (.plusSeconds ^java.time.Instant (:expires-at w) 1)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} acquired-lease
  "Acquire `req` in `w` and write both artifact files into it."
  [w req]
  (let [lease (:environment/lease (fx/acquire w (:a w) req))]
    (run! #(env/write-file! (:c w) (:a w) lease % "contents") [log-path report-path])
    lease))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-accepted-references-are-recorded-and-read-back
  (let [w (outage-world)
        lease (acquired-lease w (fx/request w (:a w)))
        persist! #(env/persist-artifacts! (:c w) (:a w) lease [%])
        stored (into (persist! log-path) (persist! report-path))]
    (is (= stored (env/artifacts (:c w) (:a w) lease)))
    (is (every? #(m/validate schema/Receipt %) (faults/receipts-of w :environment/artifacts)))
    (is (= :anomalies.agent-environment/forged-tenant (reason (env/artifacts (:c w) (:b w) lease))))
    (testing "given the environment cancelled, then past its expiry → still readable for audit"
      (env/cancel! (:c w) (:a w) lease)
      (is (= stored (env/artifacts (faults/controller-over w (:inner w) {:clock (past-expiry w)}) (:a w) lease))))))

(deftest ^{:stratum 2} test-a-failed-path-records-only-what-was-stored
  (let [w (outage-world)
        lease (acquired-lease w (fx/request w (:a w)))
        result (env/persist-artifacts! (:c w) (:a w) lease [log-path missing-path])]
    (is (= :not-found (:anomaly/type result)))
    (is (= [log-path] (mapv :artifact/path (env/artifacts (:c w) (:a w) lease))))))

(deftest ^{:stratum 2} test-a-persist-that-stored-nothing-writes-nothing
  (let [w (outage-world)
        lease (acquired-lease w (fx/request w (:a w)))]
    (swap! (:faults w) assoc :writes 0)
    (is (= :not-found (:anomaly/type (env/persist-artifacts! (:c w) (:a w) lease [missing-path]))))))

(deftest ^{:stratum 2} test-references-the-ledger-did-not-record-are-not-returned
  (let [w (outage-world)
        lease (acquired-lease w (fx/request w (:a w)))]
    (swap! (:faults w) assoc :writes 0)
    (is (= :anomalies.agent-environment/ledger-unavailable (reason (env/persist-artifacts! (:c w) (:a w) lease [log-path]))))
    (swap! (:faults w) assoc :writes nil)
    (is (= [[:outcome/applied :anomalies.agent-environment/ledger-unavailable]]
           (mapv (juxt :receipt/outcome :receipt/reason) (faults/receipts-of w :environment/persist-artifacts))))
    (is (= [] (env/artifacts (:c w) (:a w) lease)))))

(deftest ^{:stratum 2} test-a-persist-whose-entry-was-released-records-nothing
  (let [w (outage-world)
        req (fx/request w (:a w))
        k (lease/request-key req)
        lease (acquired-lease w req)]
    (swap! (:faults w) assoc :before-write #(released-under! w k))
    (is (= :anomalies.agent-environment/environment-released (reason (env/persist-artifacts! (:c w) (:a w) lease [log-path]))))
    (is (nil? (get-in (store/read-entry (:inner w) k) [:ledger/entry :entry/artifacts])))))

(deftest ^{:stratum 2} test-references-outlive-their-generation-and-their-service
  (let [w (outage-world)
        req (fx/request w (:a w))
        first-lease (acquired-lease w req)
        stored (env/persist-artifacts! (:c w) (:a w) first-lease [log-path])]
    (env/release! (:c w) (:a w) first-lease)
    (let [next-lease (:environment/lease (fx/acquire w (:a w) req))
          file (export-path)
          target (env/memory-ledger)]
      (is (= 2 (:lease/generation next-lease)))
      (is (= stored (env/artifacts (:c w) (:a w) next-lease)))
      (testing "given the ledger exported and restored into a fresh service → the references come with it"
        (env/export-ledger! (:inner w) file)
        (env/restore-ledger! target file)
        (is (= stored (env/artifacts (faults/controller-over w target) (:a w) next-lease)))))))
