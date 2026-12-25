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
(ns ai.miniforge.agent.planner.plan
  "The planner's output: the plan schema, reading a plan from the LLM
   response, its validation and repair, and task ordering."
  (:require
   [ai.miniforge.agent.acceptance-criteria :as criteria]
   [ai.miniforge.schema.interface :as schema]
   [clojure.edn :as edn]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} PlanTask
  [:map
   [:task/id uuid?]
   [:task/description [:string {:min 1}]]
   [:task/type [:enum :implement :test :review :design :deploy :configure]]
   [:task/dependencies {:optional true} [:vector uuid?]]
   [:task/acceptance-criteria {:optional true} [:vector [:string {:min 1}]]]
   [:task/estimated-effort {:optional true} [:enum :small :medium :large :xlarge]]
   [:task/component {:optional true} [:string {:min 1}]]
   [:task/exclusive-files {:optional true} [:vector [:string {:min 1}]]]
   [:task/stratum {:optional true} [:int {:min 0}]]
   ;; Multi-parent merge strategy — only meaningful when
   ;; `:task/dependencies` has 2+ entries. Default `:git-merge` (ort for
   ;; 2 effective parents, octopus for 3+). `:sequential-merge` applies
   ;; parents one-at-a-time as pairwise merges in declaration order.
   ;; See specs/informative/I-DAG-MULTI-PARENT-MERGE.md §4. Single-
   ;; parent and zero-dep tasks ignore this key.
   [:task/merge-strategy {:optional true}
    [:enum :git-merge :sequential-merge]]])

(defn ^{:stratum 0} parse-plan-response
  "Parse the LLM response to extract a plan.
   Handles both EDN in code blocks and plain EDN.
   Returns nil if the parsed result is not a map."
  [response-content]
  (try
    (let [parsed (if-let [match (re-find #"```(?:clojure|edn)?\s*\n([\s\S]*?)\n```" response-content)]
                   (edn/read-string (second match))
                   ;; Try to parse the whole response as EDN
                   (edn/read-string response-content))]
      ;; Validate that the parsed result is a map (plan should be a map)
      (when (map? parsed)
        parsed))
    (catch Exception _
      ;; Return nil if parsing fails
      nil)))

;; No fallback plan: a silent fallback masks real failures. Plan
;; generation fails with evidence instead (see the invoke-fn in
;; ai.miniforge.agent.planner/create-planner).
(defn ^{:stratum 0} repair-plan
  "Attempt to repair a plan based on validation errors."
  [plan errors _context]
  ;; Simple repair strategies based on common errors
  (let [repaired (atom plan)]
    ;; Fix missing required fields
    (when-not (:plan/id @repaired)
      (swap! repaired assoc :plan/id (random-uuid)))

    (when-not (:plan/name @repaired)
      (swap! repaired assoc :plan/name "unnamed-plan"))

    (when-not (:plan/tasks @repaired)
      (swap! repaired assoc :plan/tasks []))

    ;; Fix tasks without IDs
    (swap! repaired update :plan/tasks
           (fn [tasks]
             (mapv (fn [task]
                     (cond-> task
                       (not (:task/id task))
                       (assoc :task/id (random-uuid))

                       (not (:task/description task))
                       (assoc :task/description "Task description needed")

                       (not (:task/type task))
                       (assoc :task/type :implement)))
                   tasks)))

    ;; Remove invalid dependencies
    (let [valid-ids (set (map :task/id (:plan/tasks @repaired)))]
      (swap! repaired update :plan/tasks
             (fn [tasks]
               (mapv (fn [task]
                       (if-let [deps (:task/dependencies task)]
                         (assoc task :task/dependencies
                                (vec (filter valid-ids deps)))
                         task))
                     tasks))))

    {:status :success
     :output @repaired
     :repairs-made (when (not= plan @repaired)
                     {:original-errors errors})}))

(defn ^{:stratum 0} ensure-task-ids
  "Ensure all tasks in a plan have proper UUIDs."
  [tasks]
  (mapv (fn [t] (update t :task/id #(or % (random-uuid)))) tasks))

(defn ^{:stratum 0} validate-already-satisfied
  "Check that an already-satisfied claim is backed by evidence.
   Returns {:valid? bool :reason string}.

   Rejects when:
   - No evidence provided
   - Evidence vector is empty
   - Acceptance criteria reference specific function names that
     don't appear, as whole names, in any evidence :proof or :satisfied-by
     fields"
  [plan acceptance-criteria]
  (let [evidence (get plan :plan/evidence [])
        required (criteria/items acceptance-criteria)]
    (cond
      (empty? evidence)
      {:valid? false :reason "No evidence provided for already-satisfied claim"}

      (and required
           (let [evidenced (->> evidence
                                (mapcat (juxt :proof :satisfied-by))
                                ;; What stands before a slash is a namespace or
                                ;; a folder, not a function. A dot inside a name
                                ;; is part of it, so neither is a file name. An
                                ;; apostrophe ends a name, as in "f's value".
                                (mapcat #(re-seq #"(?:[\w.*+!?<>=-]+/)*+([\w*+!?<>=-]+(?:\.[\w*+!?<>=-]+)*)" (str %)))
                                (map second)
                                set)
                 ;; Function names in backticks, without their namespace:
                 ;; evidence often names the file instead.
                 fn-names (->> required
                               (mapcat #(re-seq #"`(?:[\w.-]+/)?([a-z][\w*+<>=-]*[!?]?)`" %))
                               (map second)
                               (remove #{"true" "false" "nil"}))]
             (some (complement evidenced) fn-names)))
      {:valid? false :reason "Acceptance criteria reference functions not found in evidence"}

      :else
      {:valid? true})))

(defn ^{:stratum 0} plan-summary
  [plan]
  {:id (:plan/id plan)
   :name (:plan/name plan)
   :task-count (count (:plan/tasks plan))
   :complexity (:plan/estimated-complexity plan)
   :risk-count (count (:plan/risks plan))})

(defn ^{:stratum 0} task-dependency-order
  [plan]
  (let [tasks (:plan/tasks plan)
        task-map (into {} (map (juxt :task/id identity) tasks))
        deps-map (into {} (map (fn [t] [(:task/id t) (set (:task/dependencies t []))]) tasks))]
    ;; Simple topological sort using Kahn's algorithm
    (loop [remaining (set (keys task-map))
           satisfied #{}
           result []]
      (if (empty? remaining)
        result
        (let [ready (filter (fn [id]
                              (every? satisfied (get deps-map id #{})))
                            remaining)]
          (if (empty? ready)
            ;; Cycle detected, return what we have
            (into result (map task-map remaining))
            (recur (apply disj remaining ready)
                   (into satisfied ready)
                   (into result (map task-map ready)))))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Plan
  [:map
   [:plan/id uuid?]
   [:plan/name [:string {:min 1}]]
   [:plan/tasks [:vector PlanTask]]
   [:plan/estimated-complexity {:optional true} [:enum :low :medium :high]]
   [:plan/risks {:optional true} [:vector [:string {:min 1}]]]
   [:plan/assumptions {:optional true} [:vector [:string {:min 1}]]]
   [:plan/created-at {:optional true} inst?]])

(defn ^{:stratum 1} finalize-plan
  "Ensure a plan has proper ID, task IDs, and timestamp."
  [plan]
  (-> plan
      (update :plan/id #(or % (random-uuid)))
      (update :plan/tasks ensure-task-ids)
      (assoc :plan/created-at (java.util.Date.))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} validate-plan
  [plan]
  (let [schema-valid? (m/validate Plan plan)]
    (if-not schema-valid?
      {:valid? false
       :errors (schema/explain Plan plan)}
      ;; Additional structural validations
      (let [task-ids (set (map :task/id (:plan/tasks plan)))
            ;; Check for invalid dependency references
            invalid-deps (for [task (:plan/tasks plan)
                               dep (:task/dependencies task)
                               :when (not (contains? task-ids dep))]
                           {:task (:task/id task)
                            :invalid-dependency dep})
            ;; Check for circular dependencies (simple check)
            has-self-dep? (some (fn [task]
                                  (some #{(:task/id task)} (:task/dependencies task)))
                                (:plan/tasks plan))]
        (cond
          (seq invalid-deps)
          {:valid? false
           :errors {:dependencies (str "Invalid dependency references: " (pr-str invalid-deps))}}

          has-self-dep?
          {:valid? false
           :errors {:dependencies "Task has circular self-dependency"}}

          :else
          {:valid? true :errors nil})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Validate a plan
  (validate-plan {:plan/id (random-uuid)
                  :plan/name "test-plan"
                  :plan/tasks []})
  ;; => {:valid? true, :errors nil}

  ;; Get task order
  (let [id-a (random-uuid)
        id-b (random-uuid)]
    (task-dependency-order
     {:plan/tasks [{:task/id id-a :task/description "A" :task/type :implement}
                   {:task/id id-b :task/description "B" :task/type :test
                    :task/dependencies [id-a]}]}))

  :leave-this-here)
