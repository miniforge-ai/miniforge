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
   [ai.miniforge.job-runner.in-process :as adapter]
   [ai.miniforge.job-runner.in-process-config :as config]
   [ai.miniforge.job-runner.interface :as runner]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [throw+]])
  (:import [java.io StringReader]
           [java.util.concurrent ThreadPoolExecutor]))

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

(defn- ^{:stratum 0} launch [run-id claim! finish!]
  {:launch/run-id run-id
   :launch/workflow {:id "blocks" :version "1.0.0"}
   :launch/inputs {}
   :launch/claim! claim!
   :launch/finish! finish!})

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

(deftest ^{:stratum 1} test-shutdown-releases-the-executor-queue
  (testing "given a taken workflow held at shutdown → queued tasks are removed before the deadline"
    (let [^ThreadPoolExecutor pool (#'adapter/worker-pool 1 2)
          gate (promise)
          running (promise)
          finished (promise)
          queued-claim? (atom false)
          running-id (random-uuid)
          queued-id (random-uuid)
          settings (StringReader. "{:concurrency 1 :capacity 2 :shutdown-wait-ms 25}")
          instance (with-redefs-fn {#'adapter/worker-pool (constantly pool)}
                     #(runner/in-process-runner
                       {:load-workflow identity
                        :run-workflow! (fn [& _] (deliver running true) @gate :completed)}
                       settings))]
      (try
        (runner/start! instance (launch running-id (constantly true) #(deliver finished %)))
        (is (true? (deref running 1000 false)))
        (runner/start! instance (launch queued-id #(reset! queued-claim? true) identity))
        (is (= 1 (.size (.getQueue pool))))
        (is (= {:job-runner/dropped #{queued-id} :job-runner/unfinished #{running-id}}
               (runner/shutdown! instance)))
        (is (.isEmpty (.getQueue pool)))
        (deliver gate true)
        (is (= :completed (deref finished 1000 nil)))
        (is (false? @queued-claim?))
        (finally
          (deliver gate true)
          (runner/shutdown! instance))))))

(comment
  (test-production-adapter-conforms))
