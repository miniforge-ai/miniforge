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
(ns ai.miniforge.job-runner.in-process-config-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.in-process-config :as config]
   [ai.miniforge.job-runner.interface :as runner]
   [clojure.test :refer [deftest is testing]])
  (:import [java.io StringReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} valid-settings {:concurrency 1 :capacity 3 :shutdown-wait-ms 25})

(defn- ^{:stratum 0} parse [value]
  (config/settings (StringReader. (pr-str value))))

(deftest ^{:stratum 0} test-runner-needs-both-driver-functions
  (testing "given an incomplete driver → no runner is created"
    (is (= :anomalies.job-runner/invalid-driver
           (anomaly/subtype (runner/in-process-runner {:load-workflow identity}))))))

(deftest ^{:stratum 0} test-requested-limits-reach-only-the-limited-driver
  (let [run-id (random-uuid)
        workflow {:id "sample" :version "1.0.0"}
        limits {:cpu-millicores 500 :memory-mib 256}
        checked (atom 0)
        args (promise)
        outcome (promise)
        driver {:load-workflow identity :run-workflow! (constantly :failed)}
        launch {:launch/run-id run-id :launch/workflow workflow :launch/inputs {"name" "fixture"}
                :launch/resources limits :launch/claim! #(do (swap! checked inc) true)
                :launch/finish! #(deliver outcome %)}
        ordinary (runner/in-process-runner driver)
        limited (runner/in-process-runner
                 (assoc driver :run-limited-workflow! (fn [& request] (deliver args request) :completed)))]
    (try
      (is (false? (runner/resource-limits? ordinary)))
      (is (= :anomalies.job-runner/unsupported-resource-limits (anomaly/subtype (runner/start! ordinary launch))))
      (is (zero? @checked))
      (is (true? (runner/resource-limits? limited)))
      (is (= {:job-runner/run-id run-id} (runner/start! limited launch)))
      (is (= :completed (deref outcome 2000 :timed-out)))
      (is (= [workflow run-id {"name" "fixture"} limits] (deref args 2000 nil)))
      (is (= 1 @checked))
      (finally
        (runner/shutdown! ordinary)
        (runner/shutdown! limited)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-settings-validated-before-use
  (testing "given shipped or valid settings → the values are available"
    (is (not (anomaly/anomaly? (config/shipped))))
    (is (= valid-settings (parse valid-settings))))
  (testing "given settings that cannot provide a bounded runner → a startup fault"
    (doseq [settings [(assoc valid-settings :concurrency 0)
                      (assoc valid-settings :capacity 1)
                      (assoc valid-settings :shutdown-wait-ms 0)
                      (assoc valid-settings :extra true)
                      (dissoc valid-settings :concurrency)]]
      (is (= :anomalies.job-runner/invalid-settings (anomaly/subtype (parse settings))))))
  (testing "given malformed or concatenated EDN → startup refuses"
    (is (= :anomalies.job-runner/unreadable-settings
           (anomaly/subtype (config/settings (StringReader. "[")))))
    (is (= :anomalies.job-runner/invalid-settings
           (anomaly/subtype (config/settings (StringReader. (str (pr-str valid-settings) " {}"))))))))

(comment
  (test-settings-validated-before-use))
