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
(ns ai.miniforge.workflow.dag-plan-dependents
  "Give each DAG task the plan's tasks that depend on it. A task's worktree
   holds only its dependencies' work, so only a task that depends on this
   one, directly or through others, can add a caller of its code. Its
   reviewer reads them to tell a caller still to come from a missing one."
  (:require
   [ai.miniforge.workflow.dag-plan-component-deps :as component-deps]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} dependent-summary [dependent]
  (select-keys dependent [:task/description :task/acceptance-criteria :task/exclusive-files]))

(defn ^{:stratum 0} depends-on? [deps-map id other]
  (and (not= id (:task/id other))
       (component-deps/reaches? deps-map (:task/id other) id)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-dependent-tasks [deps-map dag-tasks task]
  (let [dependents (filterv #(depends-on? deps-map (:task/id task) %) dag-tasks)]
    (cond-> task
      (seq dependents) (assoc :task/dependent-tasks (mapv dependent-summary dependents)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} add-dependent-tasks
  "DAG-TASKS, each with `:task/dependent-tasks`: a summary of every task that
   reaches it through the final `:task/deps`, in plan order. A task nothing
   depends on gets no key."
  [dag-tasks]
  (let [deps-map (component-deps/task-deps-map dag-tasks)]
    (mapv #(with-dependent-tasks deps-map dag-tasks %) dag-tasks)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (add-dependent-tasks [{:task/id :reader :task/deps []
                         :task/description "Read a policy document from a URL."}
                        {:task/id :cli :task/deps [:reader]
                         :task/description "Add miniforge policy compile <url>."}])

  :leave-this-here)
