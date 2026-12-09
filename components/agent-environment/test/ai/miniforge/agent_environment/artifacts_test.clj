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

(defn- ^{:stratum 0} moved-under!
  "Move `k`'s entry in `w`'s ledger to `state` as a rival controller would,
   so the owner's next record finds it there."
  [w k state]
  (let [{:ledger/keys [entry revision]} (store/read-entry (:inner w) k)]
    (store/write-entry! (:inner w) k revision (assoc entry :entry/state state))))

(defn- ^{:stratum 0} colleague
  "Another principal of `acting`'s tenant."
  [acting]
  (assoc acting :acting/principal-id (random-uuid)))

(defn- ^{:stratum 0} same-key
  "`req`'s tenant, run and task, requested by `acting`."
  [w acting req]
  (fx/request w acting (:environment/task-id req) (:environment/template-hash req)))

(defn- ^{:stratum 0} past-expiry [w] (constantly (.plusSeconds ^java.time.Instant (:expires-at w) 1)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} taken-over!
  "Release `lease` through `rival`, then have another principal of its tenant
   take `req`'s key and persist a file there, as a rival controller would."
  [w rival lease req]
  (env/release! rival (:a w) lease)
  (let [other (colleague (:a w))
        taken (:environment/lease (env/acquire! rival other (fx/provision-grant w other) (same-key w other req)))]
    (env/write-file! rival other taken log-path "contents")
    (env/persist-artifacts! rival other taken [log-path])))

(defn- ^{:stratum 1} acquired-lease
  "Acquire `req` for `acting` through `c`, tenant a through `w`'s own
   controller by default, and write both artifact files into it."
  ([w req] (acquired-lease w (:c w) (:a w) req))
  ([w c acting req]
   (let [lease (:environment/lease (env/acquire! c acting (fx/provision-grant w acting) req))]
     (run! #(env/write-file! c acting lease % "contents") [log-path report-path])
     lease)))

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
    (testing "given the ledger takes only the call's admission and its clearing → the persist's own failure"
      (swap! (:faults w) assoc :writes 2)
      (is (= :not-found (:anomaly/type (env/persist-artifacts! (:c w) (:a w) lease [missing-path])))))))

(deftest ^{:stratum 2} test-references-the-ledger-did-not-record-are-not-returned
  (let [w (outage-world)
        lease (acquired-lease w (fx/request w (:a w)))]
    (swap! (:faults w) assoc :writes 1)
    (is (= :anomalies.agent-environment/ledger-unavailable (reason (env/persist-artifacts! (:c w) (:a w) lease [log-path]))))
    (swap! (:faults w) assoc :writes nil)
    (is (= [[:outcome/applied :anomalies.agent-environment/ledger-unavailable]]
           (mapv (juxt :receipt/outcome :receipt/reason) (faults/receipts-of w :environment/persist-artifacts))))
    (is (= [] (env/artifacts (:c w) (:a w) lease)))))

(deftest ^{:stratum 2} test-a-persist-whose-entry-a-rival-moved-records-nothing
  (doseq [[state refused] [[:state/released :anomalies.agent-environment/environment-released]
                           [:state/releasing :anomalies.agent-environment/environment-releasing]
                           [:state/cleanup-uncertain :anomalies.agent-environment/cleanup-uncertain]]]
    (testing (str "given a rival moved the entry to " state " before the record → refused, nothing recorded")
      (let [w (outage-world)
            req (fx/request w (:a w))
            k (lease/request-key req)
            lease (acquired-lease w req)]
        (swap! (:faults w) assoc :before-write #(moved-under! w k state))
        (is (= refused (reason (env/persist-artifacts! (:c w) (:a w) lease [log-path]))))
        (is (nil? (get-in (store/read-entry (:inner w) k) [:ledger/entry :entry/artifacts])))))))

(deftest ^{:stratum 2} test-a-read-whose-key-changed-hands-is-refused
  (let [w (outage-world)
        req (fx/request w (:a w))
        lease (acquired-lease w req)
        rival (faults/controller-over w (:inner w))
        take-over! (partial taken-over! w rival lease req)]
    (env/persist-artifacts! (:c w) (:a w) lease [report-path])
    (testing "given the key released and taken by another principal between the call's checks and its read → stale-lease"
      (swap! (:faults w) assoc :before-read #(swap! (:faults w) assoc :before-read take-over!))
      (is (= :anomalies.agent-environment/stale-lease (reason (env/artifacts (:c w) (:a w) lease)))))
    (testing "given the ledger down for the read after the call's checks → its anomaly"
      (let [lease (acquired-lease w (fx/request w (:a w)))
            ledger-down! #(swap! (:faults w) assoc :reads? false)]
        (swap! (:faults w) assoc :before-read #(swap! (:faults w) assoc :before-read ledger-down!))
        (is (= :anomalies.agent-environment/ledger-unavailable (reason (env/artifacts (:c w) (:a w) lease))))))))

(deftest ^{:stratum 2} test-another-principal-that-takes-the-key-reads-only-its-own
  (let [w (outage-world)
        req (fx/request w (:a w))
        other (colleague (:a w))
        first-lease (acquired-lease w req)
        mine (env/persist-artifacts! (:c w) (:a w) first-lease [log-path])]
    (env/release! (:c w) (:a w) first-lease)
    (let [their-lease (acquired-lease w (:c w) other (same-key w other req))
          theirs (env/persist-artifacts! (:c w) other their-lease [report-path])]
      (is (= theirs (env/artifacts (:c w) other their-lease)))
      (testing "given the first principal takes the key back → it reads its own again"
        (env/release! (:c w) other their-lease)
        (is (= mine (env/artifacts (:c w) (:a w) (acquired-lease w req))))))))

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
