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
(ns ai.miniforge.job-runner.in-process-integration-test
  (:require
   [ai.miniforge.job-runner.in-process-config :as config]
   [ai.miniforge.job-runner.interface :as runner]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} driver [{:keys [workflows observe!]}]
  {:load-workflow (fn [{:keys [id]}] (when-not (= :unknown (get workflows id)) (get workflows id)))
   :run-workflow! (fn [workflow run-id inputs]
                    (observe! run-id inputs)
                    (case workflow
                      :completes :completed
                      :fails :failed
                      :cancels :cancelled
                      :throws (throw+ {:type ::workflow-fault})
                      (do @(:blocks workflow) :completed)))})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-production-adapter-conforms
  (testing "given the shipped in-process runner → every JobRunner guarantee holds"
    (let [settings (config/shipped)
          harness (assoc (select-keys settings [:concurrency :capacity])
                         :build #(runner/in-process-runner (driver %)))
          checks (runner/check-adapter harness)]
      (is (= 14 (count checks)))
      (doseq [{:check/keys [id passed? expected actual]} checks]
        (is passed? (pr-str {:id id :expected expected :actual actual}))))))

(comment
  (test-production-adapter-conforms))
