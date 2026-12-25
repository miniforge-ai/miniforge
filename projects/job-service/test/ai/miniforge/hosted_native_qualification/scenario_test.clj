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
(ns ai.miniforge.hosted-native-qualification.scenario-test
  (:require
   [ai.miniforge.hosted-native-qualification.fake-target :as fake]
   [ai.miniforge.hosted-native-qualification.scenario :as scenario]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.http-fixture :as fixture]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.qualification.interface :as qualification]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-report [factory settings]
  (let [dir (str (Files/createTempDirectory "native-qualification" (make-array FileAttribute 0)))]
    (try+
      (let [result (scenario/run! factory settings {:root "../.." :out-dir dir :command ["synthetic-test"]})]
        (is (qualification/valid-report? (:report result)))
        (is (some? (:paths result)))
        (:report result))
      (finally (fixture/remove-fixture! dir)))))

(defn- ^{:stratum 0} statuses [report]
  (into {} (map (juxt :criterion/id :criterion/status)) (:report/criteria report)))

(defn- ^{:stratum 0} substitute-first-job [inspect reads other state svc material id]
  (let [job (inspect svc material id)
        foreign (assoc job :run-id other :execution {:state state :attempt 1})]
    (is (m/validate contract/Job foreign))
    (if (= 1 (swap! reads inc)) foreign job)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} synthetic-service-exercises-one-run-and-records-cleanup
  (let [calls (atom [])
        report (run-report (partial fake/factory calls {}) fake/config)]
    (is (= :hosted-native/synthetic (:report/gate-id report)))
    (is (= "Synthetic hosted worker happy path" (:report/gate-title report)))
    (is (= "Authenticated submission and same-key replay name one run"
           (get-in report [:report/criteria 0 :criterion/description])))
    (is (= #{:status/pass} (set (vals (statuses report)))))
    (is (= 2 (count @calls)))
    (is (= :released (last @calls)))
    (is (re-find #"Create qualification.txt" (get-in @calls [0 1 "task"])))))

(deftest ^{:stratum 1} negative-evidence-does-not-pass-or-leak
  (doseq [[fault criterion] [[:fixture :fixture] [:binding :native] [:secret :native] [:cleanup :cleanup]]]
    (testing (name fault)
      (let [calls (atom [])
            report (run-report (partial fake/factory calls {fault true}) fake/config)]
        (is (= :status/fail (get (statuses report) criterion)))
        (is (= :verdict/fail (:report/verdict report)))
        (is (= :released (last @calls)))
        (is (not (re-find #"private bearer payload" (pr-str report))))))))

(deftest ^{:stratum 1} authentication-refusal-still-attempts-cleanup
  (let [calls (atom [])
        report (run-report (partial fake/factory calls {:authentication true}) fake/config)]
    (is (= :status/fail (:submission (statuses report))))
    (is (= :status/unrun (:execution (statuses report))))
    (is (= :status/unrun (:native (statuses report))))
    (is (= [:released] @calls))))

(deftest ^{:stratum 1} invalid-config-does-not-open-target
  (let [calls (atom [])
        report (run-report (partial fake/factory calls {}) (dissoc fake/config :factory-sha256))]
    (is (= :verdict/incomplete (:report/verdict report)))
    (is (= #{:status/unrun} (set (vals (statuses report)))))
    (is (empty? @calls))))

(deftest ^{:stratum 1} timeout-is-not-completion-and-still-cleans-up
  (let [calls (atom [])
        settings (assoc fake/config :timeout-ms 1)
        report (run-report (partial fake/factory calls {:timeout true}) settings)]
    (is (= :status/fail (:execution (statuses report))))
    (is (= :verdict/fail (:report/verdict report)))
    (is (some #{:released} @calls))))

(deftest ^{:stratum 1} inspect-must-return-the-requested-run
  (doseq [state [:running :completed]]
    (testing (name state)
      (let [calls (atom [])
            reads (atom 0)
            other (random-uuid)
            substitute (partial substitute-first-job service/inspect reads other state)
            report (with-redefs [service/inspect substitute]
                     (run-report (partial fake/factory calls {}) fake/config))
            rows (into {} (map (juxt :criterion/id :criterion/observed)) (:report/criteria report))
            requested (get-in rows [:submission :run-id])]
        (is (= 1 @reads))
        (is (uuid? requested))
        (is (= {:run-id requested :execution nil} (:execution rows)))
        (is (= requested (get-in rows [:cleanup :run-id])))
        (is (= :status/fail (:execution (statuses report))))
        (is (= :verdict/fail (:report/verdict report)))
        (is (= :status/pass (:cleanup (statuses report))))
        (is (= [:released] (filterv #{:released} @calls)))
        (is (not (.contains (pr-str report) (str other))))))))
