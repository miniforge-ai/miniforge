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
(ns ai.miniforge.workflow.dag-plan-other-tasks
  "Give each DAG task the plan's tasks whose work its worktree does not hold:
   every task but itself and those it depends on. A task that depends on it
   builds on its change; any other meets it in the review of the whole run.
   Its reviewer reads them to tell a caller or writer still to come from a
   missing one."
  (:require
   [ai.miniforge.workflow.dag-plan-component-deps :as component-deps]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} task-summary [task]
  (select-keys task [:task/description :task/acceptance-criteria :task/exclusive-files]))

(defn ^{:stratum 0} outside-base? [deps-map id other]
  (not (component-deps/reaches? deps-map id (:task/id other))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-other-plan-tasks [deps-map dag-tasks task]
  (let [others (filterv #(outside-base? deps-map (:task/id task) %) dag-tasks)]
    (cond-> task
      (seq others) (assoc :task/other-plan-tasks (mapv task-summary others)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} add-other-plan-tasks
  "DAG-TASKS, each with `:task/other-plan-tasks`: a summary of every other task
   it does not reach through the final `:task/deps`, in plan order. A task that
   reaches every other one gets no key."
  [dag-tasks]
  (let [deps-map (component-deps/task-deps-map dag-tasks)]
    (mapv #(with-other-plan-tasks deps-map dag-tasks %) dag-tasks)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (add-other-plan-tasks [{:task/id :reader :task/deps []
                          :task/description "Read a policy document from a URL."}
                         {:task/id :writer :task/deps []
                          :task/description "Record each fetch the reader makes."}
                         {:task/id :cli :task/deps [:reader]
                          :task/description "Add miniforge policy compile <url>."}])

  :leave-this-here)
