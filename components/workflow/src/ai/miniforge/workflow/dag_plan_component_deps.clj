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
(ns ai.miniforge.workflow.dag-plan-component-deps
  "Add the dependency a plan leaves out when one task names a brick that
   another task in the same plan creates (`dag-plan-bricks`).

   A task runs in a worktree built from its dependencies' branches only.
   When a planner gives two tasks no edge although one task's text uses
   a brick the other creates, the naming task's worktree has no such
   brick: its code drops the dependency or builds a stand-in, and the
   plan's own description no longer matches the work.

   Every task that lists a new brick's `deps.edn` writes the brick. Its
   creators are the first writers, those that reach no other writer;
   a later writer only edits what a first writer made."
  (:require
   [ai.miniforge.workflow.dag-plan-bricks :as bricks]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} reaches?
  "True when task FROM is task TO or reaches it through DEPS-MAP, a map
   of task id to the set of its dependency ids."
  [deps-map from to]
  (loop [frontier [from]
         seen #{}]
    (if-let [[id & more] (seq frontier)]
      (cond
        (= id to) true
        (contains? seen id) (recur more seen)
        :else (recur (into (vec more) (get deps-map id)) (conj seen id)))
      false)))

(defn ^{:stratum 0} brick-writers
  "Map of each brick directory a task in DAG-TASKS creates to the set of
   ids of the tasks that list its `deps.edn`."
  [dag-tasks existing-brick?]
  (apply merge-with into {}
         (for [task dag-tasks
               brick-dir (bricks/created-bricks task existing-brick?)]
           {brick-dir #{(:task/id task)}})))

(defn ^{:stratum 0} creator-candidates
  "One `{:task/id :creator :brick}` entry per task in DAG-TASKS that names
   a brick it does not write, for each of the brick's CREATORS. WRITERS
   and CREATORS map a brick directory to a set of task ids. Tasks come in
   stratum order, so an earlier task's edge is in place before a later
   task that reaches the creator through it is considered."
  [dag-tasks writers creators]
  (for [task (sort-by #(get % :task/stratum 0) dag-tasks)
        [brick-dir brick-creators] (sort creators)
        creator (sort-by str brick-creators)
        :when (and (not (contains? (get writers brick-dir) (:task/id task)))
                   (bricks/names-brick? task brick-dir))]
    {:task/id (:task/id task) :creator creator :brick brick-dir}))

(defn ^{:stratum 0} task-deps-map
  "Map of each task id in DAG-TASKS to the set of its dependency ids."
  [dag-tasks]
  (into {} (map (juxt :task/id (comp set :task/deps))) dag-tasks))

(defn ^{:stratum 0} with-creators
  "DAG-TASKS with the creator of each ADDED entry appended to its task's
   `:task/deps`, after the deps the task already has, which keep the
   order they come in."
  [dag-tasks added]
  (let [added-by-task (group-by :task/id added)]
    (mapv #(update % :task/deps into (map :creator) (get added-by-task (:task/id %)))
          dag-tasks)))

(defn ^{:stratum 0} add-edge
  "STATE with CANDIDATE's task depending on its creator, and CANDIDATE
   recorded as added."
  [state candidate]
  (-> state
      (update-in [:deps-map (:task/id candidate)] conj (:creator candidate))
      (update :added conj candidate)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} first-writers
  "The WRITERS that reach no other writer through DEPS-MAP: the tasks
   that create the brick rather than edit it after its creation."
  [deps-map writers]
  (set (for [id writers
             :when (not-any? #(and (not= id %) (reaches? deps-map id %)) writers)]
         id)))

(defn ^{:stratum 1} add-candidate
  "Reduce step over creator candidates. STATE is
   `{:deps-map {...} :added [...] :skipped [...]}`. A task that already
   reaches the creator needs no edge; one the creator already reaches
   would close a cycle, so CANDIDATE is recorded as skipped."
  [state candidate]
  (let [deps-map (:deps-map state)
        task-id (:task/id candidate)
        creator (:creator candidate)]
    (cond
      (reaches? deps-map task-id creator) state
      (reaches? deps-map creator task-id) (update state :skipped conj candidate)
      :else (add-edge state candidate))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} add-creator-deps
  "Make each task in DAG-TASKS that names a brick it does not write
   depend on each of the brick's creators, unless it already reaches the
   creator or the edge would close a cycle. EXISTING-BRICK? is true for a
   brick directory, such as `components/canary`, that already exists at
   the base the tasks start from.

   Returns `{:tasks [...] :added [...] :skipped [...]}`. Each `:added` or
   `:skipped` entry is `{:task/id <id> :creator <task id> :brick <dir>}`.
   A task's added creators follow its own deps in `:task/deps`."
  [dag-tasks existing-brick?]
  (let [plan-deps (task-deps-map dag-tasks)
        writers (brick-writers dag-tasks existing-brick?)
        creators (update-vals writers #(first-writers plan-deps %))
        candidates (creator-candidates dag-tasks writers creators)
        initial {:deps-map plan-deps :added [] :skipped []}
        {:keys [added skipped]} (reduce add-candidate initial candidates)]
    {:tasks (with-creators dag-tasks added)
     :added added
     :skipped skipped}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (add-creator-deps [{:task/id :a :task/deps #{}
                      :task/exclusive-files ["components/widget/deps.edn"]}
                     {:task/id :b :task/deps #{}
                      :task/description "Calls widget.interface/render."}]
                    (constantly false))

  :leave-this-here)
