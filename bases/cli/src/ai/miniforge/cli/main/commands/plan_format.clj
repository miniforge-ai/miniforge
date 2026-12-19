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
(ns ai.miniforge.cli.main.commands.plan-format
  "The two file formats `mf run` executes directly: a plan file, and a DAG
   file normalized into a plan."
  (:import
   [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} deterministic-uuid
  "Generate a deterministic UUID from a string id (for DAG task-id → UUID conversion)."
  [s]
  (UUID/nameUUIDFromBytes (.getBytes (str s) "UTF-8")))

(defn ^{:stratum 0} detect-plan-format
  "Detect whether input is already plan format or needs conversion."
  [parsed]
  (cond
    (:plan/id parsed) :plan
    (:dag-id parsed)  :dag
    :else             nil))

(def ^{:stratum 0} ^:private plan-task-passthrough-keys
  "Plan-task keys a DAG-file task spells the same way. Normalization copies
   them unchanged when present, so a DAG file's tasks are scheduled and
   scoped as a plan file's are."
  [:task/exclusive-files :task/component :task/stratum])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} normalize-dag-task
  "Normalize a DAG-format task to plan-format task."
  [task]
  (let [task-id (if (uuid? (:task/id task))
                  (:task/id task)
                  (deterministic-uuid (:task/id task)))
        deps (or (:task/dependencies task)
                 (when-let [d (:task/deps task)]
                   (set (map #(if (uuid? %) % (deterministic-uuid %)) d)))
                 #{})
        description (or (:task/description task) (:description task))
        criteria (let [ac (or (:task/acceptance-criteria task)
                              (:acceptance-criteria task))]
                   (cond
                     (vector? ac) ac
                     (string? ac) [ac]
                     :else []))]
    (merge {:task/id task-id
            :task/dependencies deps
            :task/description description
            :task/acceptance-criteria criteria
            :task/type (:task/type task :implement)}
           (select-keys task plan-task-passthrough-keys))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} normalize-dag-to-plan
  "Convert DAG format ({:dag-id, :tasks}) to plan format ({:plan/id, :plan/tasks})."
  [dag]
  {:plan/id (:dag-id dag)
   :plan/title (or (:description dag) (:dag-id dag))
   :plan/tasks (mapv normalize-dag-task (:tasks dag))})

(comment
  (normalize-dag-to-plan {:dag-id "example"
                          :tasks [{:task/id "a" :description "First"}
                                  {:task/id "b" :description "Second" :task/deps #{"a"}}]}))
