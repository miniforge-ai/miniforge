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
(ns ai.miniforge.workflow.dag-finalize
  "Terminal-result accounting for a DAG run: rolling up per-task
   metrics, artifacts, PR info and failure messages, propagating
   dependency failures transitively, and building the terminal result
   once no more tasks are ready."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.dag-plan :as dag-plan]
   [ai.miniforge.workflow.messages :as messages]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} find-unreached-tasks
  "Identify tasks that are neither completed nor failed — stuck due to unmet deps."
  [tasks-map completed-ids all-failed]
  (->> (keys tasks-map)
       (remove #(or (contains? completed-ids %) (contains? all-failed %)))
       (map (fn [tid]
              {:task-id tid
               :unmet-deps (vec (remove completed-ids
                                        (get-in tasks-map [tid :task/deps] #{})))}))))

(defn ^{:stratum 0} has-failed-dependency?
  "Check if a task depends on any task in the failed set."
  [task failed-ids]
  (some failed-ids (get task :task/deps #{})))

(defn- ^{:stratum 0} result-metrics
  "Extract per-task `:metrics` from a dag/ok OR dag/err result.
   `dag/ok` puts the data payload under `:data`; `dag/err` puts the
   caller-supplied data under `:error :data`. The previous rollup
   only inspected `:data`, which silently dropped every failed
   task's tokens / cost / duration at the aggregate. With 8 failed
   tasks in a dogfood run that's a 100% loss of cost telemetry."
  [result]
  (if (dag/ok? result)
    (get-in result [:data :metrics])
    (get-in result [:error :data :metrics])))

(defn- ^{:stratum 0} task-failure
  "A failed task's id and message, and the PR it opened before it failed,
   if any. That PR stays out of :pr-infos, which lists delivered work."
  [[task-id result]]
  (let [pr-info (get-in result [:error :data :pr-info])]
    (cond-> {:task-id task-id
             :message (:anomaly/message (dag/unwrap-anomaly result))}
      pr-info (assoc :pr-info pr-info))))

(defn- ^{:stratum 0} task-failure-text
  [failure]
  (messages/t :dag/task-failure failure))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} task-failures
  "Each task in ALL-FAILED that ran, with its failure message. A task failed
   only because a dependency failed never ran and has no result; a
   rate-limited task a cancel left undone has a result but is not failed."
  [all-failed all-results]
  (mapv task-failure (select-keys all-results all-failed)))

(defn- ^{:stratum 1} failure-reasons
  [failures]
  (str/join (messages/t :dag/task-failure-separator)
            (map task-failure-text failures)))

(defn ^{:stratum 1} log-unreached-tasks! [logger tasks-map completed-ids all-failed]
  (let [unreached (find-unreached-tasks tasks-map completed-ids all-failed)]
    (when (seq unreached)
      (log/info logger :dag-orchestrator :dag/unreached-tasks
                {:data {:unreached-count (count unreached)
                        :stuck-deps unreached}}))))

(defn ^{:stratum 1} propagate-failures
  "Mark tasks whose deps include any failed task as transitively failed."
  [tasks-map failed-ids]
  (loop [propagated failed-ids]
    (let [newly-failed (->> tasks-map
                            (remove (fn [[tid _]] (contains? propagated tid)))
                            (filter (fn [[_tid task]] (has-failed-dependency? task propagated)))
                            (map first)
                            set)]
      (if (empty? newly-failed)
        propagated
        (recur (into propagated newly-failed))))))

(defn ^{:stratum 1} aggregate-results [all-results]
  (let [results (vals all-results)
        artifacts (->> results (mapcat #(get-in % [:data :artifacts] [])))
        pr-infos (->> results (keep #(get-in % [:data :pr-info])) vec)
        metrics (map result-metrics results)
        total-tokens   (->> metrics (map #(get % :tokens 0))      (reduce + 0))
        total-cost     (->> metrics (map #(get % :cost-usd 0.0))  (reduce + 0.0))
        total-duration (->> metrics (map #(get % :duration-ms 0)) (reduce + 0))]
    (cond-> {:artifacts artifacts
             :total-tokens total-tokens
             :total-cost total-cost
             :total-duration total-duration}
      ;; A task whose cost is unknown leaves :total-cost incomplete.
      (some #(true? (:cost-unavailable? %)) metrics) (assoc :cost-unavailable? true)
      ;; A task whose usage is partly unknown leaves :total-tokens a lower bound.
      (some #(true? (:tokens-unavailable? %)) metrics) (assoc :tokens-unavailable? true)
      (seq pr-infos) (assoc :pr-infos pr-infos))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} failure-message
  "The run error message for a failed DAG-RESULT that lists failed tasks:
   each one's message. Nil when it lists none (a pause, a stop, or the
   iteration cap), whose own fields say what happened."
  [dag-result]
  (when-let [failures (seq (:task-failures dag-result))]
    (messages/t :dag/tasks-failed {:reasons (failure-reasons failures)})))

(defn ^{:stratum 2} finalize-dag
  "Build the terminal result when no more tasks are ready. When any task
   failed, :failed-task-ids lists ALL-FAILED sorted by text: the tasks that
   failed and the ones a failed dependency kept from running
   (`propagate-failures`). :task-failures has a message for each failed
   task that ran."
  [tasks-map completed-ids all-failed all-results sub-workflow-ids iteration logger]
  (log-unreached-tasks! logger tasks-map completed-ids all-failed)
  (let [metrics-agg (aggregate-results all-results)
        failures (task-failures all-failed all-results)
        unreached (- (count tasks-map) (count completed-ids) (count all-failed))]
    (log/info logger :dag-orchestrator :dag/completed
              {:data {:completed (count completed-ids)
                      :failed (count all-failed)
                      :unreached unreached
                      :iterations iteration}})
    (cond-> (assoc (dag-plan/dag-execution-result (count completed-ids) (count all-failed) (:artifacts metrics-agg) metrics-agg
                                                  :unreached unreached)
                   :tasks-unreached unreached
                   :sub-workflow-ids (vec sub-workflow-ids))
      (seq all-failed) (assoc :failed-task-ids (vec (sort-by str all-failed)))
      (seq failures) (assoc :task-failures failures)
      (:pr-infos metrics-agg) (assoc :pr-infos (:pr-infos metrics-agg)))))
