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
(ns ai.miniforge.workflow.dag-test-run-slots-test
  "A DAG run makes one set of test-run slots, sized by the merged config's
   [:workflow :max-concurrent-test-runs], and hands every task's
   sub-workflow that same set, so the limit holds across the run's tasks."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.schema.interface :as schema]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [clojure.test :refer [deftest is testing]])
  (:import (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private raised-limit
  "A configured limit above the default of one."
  2)

(defn- ^{:stratum 0} logged?
  [entries event]
  (boolean (some #(= event (:log/event %)) @entries)))

(def ^{:stratum 0} ^:private fan-out-plan
  "root runs alone in the first batch; left and right both depend on it,
   so they form the second batch."
  (let [root-id (random-uuid)
        tasks (for [[id description dependencies] [[root-id "root" []]
                                                   [(random-uuid) "left" [root-id]]
                                                   [(random-uuid) "right" [root-id]]]]
                {:task/id           id
                 :task/description  description
                 :task/type         :implement
                 :task/dependencies dependencies})]
    {:plan/id (random-uuid)
     :plan/name "fan-out"
     :plan/tasks tasks}))

(defn- ^{:stratum 0} recording-pipeline
  "A run-pipeline stand-in that adds each sub-workflow's opts to SUB-OPTS
   and returns the result the workflow runner returns for a sub-workflow
   that finished."
  [sub-opts]
  (fn [_workflow _input opts]
    (swap! sub-opts conj opts)
    {:execution/status :completed
     :execution/artifacts [{:status :success}]
     :execution/metrics {:tokens 0 :cost-usd 0.0 :duration-ms 0}
     :execution/phase-results {}}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-fan-out
  "Run `fan-out-plan` with CONFIGURED as the merged config's
   [:workflow :max-concurrent-test-runs]. Returns the run's result, the
   opts each task's sub-workflow got, and the run's log entries."
  [configured]
  (let [sub-opts (atom [])
        [logger entries] (log/collecting-logger)
        ctx {:logger logger
             :llm-backend ::backend
             :execution/run-pipeline-fn (recording-pipeline sub-opts)
             :execution/workflow {:workflow/pipeline [{:phase :implement}
                                                      {:phase :release}]}}]
    (with-redefs [config/load-merged-config
                  (constantly {:workflow {:max-concurrent-test-runs configured}})]
      (let [result (dag-orch/execute-plan-as-dag fan-out-plan ctx)]
        {:result result
         :sub-opts @sub-opts
         :entries entries}))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} every-task-gets-the-runs-one-set-of-slots-test
  (doseq [configured [raised-limit Integer/MAX_VALUE]]
    (testing (str "given " configured " → every task's sub-workflow gets the
                   same slots, with that many permits")
      (let [{:keys [result sub-opts entries]} (run-fan-out configured)
            slots (map :dag/test-run-slots sub-opts)]
        (is (schema/succeeded? result))
        (is (= (count (:plan/tasks fan-out-plan)) (count slots)))
        (is (instance? Semaphore (first slots)))
        (is (every? #(identical? (first slots) %) slots))
        (is (= configured (.availablePermits ^Semaphore (first slots))))
        (is (not (logged? entries :dag/test-run-limit-invalid)))))))

(deftest ^{:stratum 2} a-limit-that-is-not-a-semaphore-permit-count-is-one-slot-test
  (doseq [configured [0 -1 (inc Integer/MAX_VALUE) nil "2" 1.5]]
    (testing (str "given " (pr-str configured) " → one slot, and a warning
                   naming the configured value")
      (let [{:keys [sub-opts entries]} (run-fan-out configured)]
        (is (= 1 (.availablePermits ^Semaphore (:dag/test-run-slots (first sub-opts)))))
        (is (logged? entries :dag/test-run-limit-invalid))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-test-run-slots-test)
  :leave-this-here)
