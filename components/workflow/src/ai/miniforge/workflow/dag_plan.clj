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
(ns ai.miniforge.workflow.dag-plan
  "DAG plan analysis and conversion, split out of `dag-orchestrator`
   (rule 210 — a 1810-line namespace with a non-monotonic layer stack,
   miniforge#1317).

   Owns the result-shape constructors shared across the DAG stack
   (workflow-success/-failure, dag-execution-result/-error/-paused),
   level-traversal / parallelism analysis over a plan's task graph, and
   converting a plan's tasks into validated DAG tasks (dependency
   normalization, phantom-dep dropping, stratum auto-wiring, creator
   deps for bricks the plan creates), and the
   plan-shape logs the orchestrator emits before a run."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [ai.miniforge.workflow.dag-plan-component-deps :as component-deps]
   [ai.miniforge.workflow.dag-plan-other-tasks :as other-tasks]
   [ai.miniforge.workflow.task-id :as task-id]))

;------------------------------------------------------------------------------ Layer 0

;; Result Constructors
(def ^{:stratum 0} zero-metrics
  "Canonical zeroed metrics for DAG / inner-workflow results. Used as
   the default when no per-task metrics flow through. Single source
   of truth — configurable-result aliases this so the workflow stack
   doesn't drift on what an empty metrics map looks like."
  {:tokens 0 :cost-usd 0.0 :duration-ms 0})

(defn ^{:stratum 0} dag-execution-result [completed failed artifacts metrics-agg & {:keys [unreached] :or {unreached 0}}]
  {:success? (and (zero? failed) (zero? unreached))
   :tasks-completed completed
   :tasks-failed failed
   :artifacts (vec artifacts)
   :metrics (cond-> {:tokens (:total-tokens metrics-agg 0)
                     :cost-usd (:total-cost metrics-agg 0.0)
                     :duration-ms (:total-duration metrics-agg 0)}
              (:cost-unavailable? metrics-agg) (assoc :cost-unavailable? true)
              (:tokens-unavailable? metrics-agg) (assoc :tokens-unavailable? true))})

(defn ^{:stratum 0} dag-execution-error [completed failed error]
  {:success? false
   :tasks-completed completed
   :tasks-failed failed
   :artifacts []
   :metrics {}
   :error error})

(defn ^{:stratum 0} branch-entry
  "The branch-registry entry of a successful task RESULT that persisted a
   branch, or nil: :branch is the local worktree branch (a dependent's fork
   point), :pr-branch the branch its release pushed (nil without a PR), and
   :commit-sha the commit it last pushed to :branch, which a governed
   multi-parent dependent merges in its capsule."
  [result]
  (when-let [branch (when (dag/ok? result) (get-in result [:data :task-branch]))]
    {:branch     branch
     :pr-branch  (get-in result [:data :pr-info :branch])
     :commit-sha (get-in result [:data :task-commit-sha])}))

(defn ^{:stratum 0} dag-execution-paused
  "The result of a DAG paused for a rate limit. :branches holds the
   completed tasks' branch-registry entries, `{}` for one with no branch,
   so a resume from the checkpoint restores them."
  [completed-task-ids failed-task-ids artifacts branches decision]
  (let [reset-at (:reset-at decision)
        wait-ms (:wait-ms decision)
        auto-resume? (= :checkpoint-and-resume (:action decision))]
    {:success? false
     :paused? true
     :tasks-completed (count completed-task-ids)
     :tasks-failed (count failed-task-ids)
     :completed-task-ids (vec completed-task-ids)
     :artifacts (vec artifacts)
     :branches branches
     :pause-reason (:reason decision)
     :reset-at reset-at
     :wait-ms wait-ms
     :auto-resume? auto-resume?
     :metrics {}}))

;; Level Traversal
(def ^{:stratum 0} normalize-task-id
  "Preserve task IDs in their domain-native form (`task-id/normalize-task-id`)."
  task-id/normalize-task-id)

(defn ^{:stratum 0} build-deps-map [tasks]
  (->> tasks
       (map (fn [t] [(:task/id t) (set (:task/dependencies t []))]))
       (into {})))

(defn ^{:stratum 0} traverse-levels
  "BFS the dependency graph in ready-batches (\"levels\"), tracking the
   widest batch for parallelism estimation.

   A task id whose dependency never becomes `completed` — because it
   participates in a cycle, or because it names an id absent from
   `task-ids` entirely — would leave `ready` empty forever and spin the
   loop with no progress. Detect that stall directly (empty `ready`
   while `remaining` is non-empty) and return an
   `:anomalies/dag-unschedulable` anomaly instead."
  [task-ids deps-map]
  (loop [remaining (set task-ids)
         completed #{}
         level-count 0
         max-width 0]
    (if (empty? remaining)
      {:levels level-count :max-width max-width}
      (let [ready (->> remaining
                       (filter #(every? completed (get deps-map % #{}))))
            width (count ready)]
        (if (zero? width)
          (anomaly/sub-anomaly
           :conflict :anomalies/dag-unschedulable
           "Plan has unschedulable tasks: a dependency cycle, or a task dependency id absent from the plan's own task ids"
           ;; sort-by str so heterogeneous task-id types (UUID/keyword/
           ;; string) still produce a total order — `sort` would throw
           ;; on a mixed set.
           {:unresolved-task-ids (vec (sort-by str remaining))})
          (recur (apply disj remaining ready)
                 (into completed ready)
                 (inc level-count)
                 (max max-width width)))))))

;; Plan to DAG Conversion
(defn ^{:stratum 0} validate-deps
  "The deps that name a task in the plan, as a vector in their given
   order without repeats. Warns on the dropped phantoms."
  [task-id raw-deps valid-task-ids logger]
  (let [valid (vec (distinct (filter valid-task-ids raw-deps)))
        invalid (remove valid-task-ids raw-deps)]
    (when (seq invalid)
      (log/warn logger :dag-orchestrator :dag/phantom-deps-dropped
                {:data {:task-id task-id
                        :dropped-deps (vec invalid)}}))
    valid))

(defn ^{:stratum 0} wire-stratum-deps
  "Auto-wire dependencies from :task/stratum when explicit deps are absent.
   All tasks at stratum N depend on all tasks at stratum N-1, in the
   order the plan lists them. No-op when no tasks have :task/stratum set."
  [dag-tasks]
  (if-not (some :task/stratum dag-tasks)
    dag-tasks
    (let [by-stratum (group-by #(:task/stratum % 0) dag-tasks)]
      (mapv (fn [task]
              (let [s (:task/stratum task 0)]
                (if (and (empty? (:task/deps task []))
                         (pos? s))
                  (let [prev-ids (mapv :task/id (get by-stratum (dec s) []))]
                    (assoc task :task/deps prev-ids))
                  task)))
            dag-tasks))))

;; Branch Resolution
(defn ^{:stratum 0} default-spec-branch
  "Branch the orchestrator should treat as the spec's parent — the one root
   tasks acquire off and dep-resolution falls back to.

   Shared by dag-sub-workflow (v1 single-parent base resolution) and
   dag-merge (v2 empty-registry fallback) — lives here, the lowest layer
   in the DAG stack, so neither has to depend on the other for it."
  [context]
  (or (get-in context [:execution/opts :branch])
      (get-in context [:execution/branch])
      "main"))

;; Plan-shape logging (moved from dag-orchestrator)
(defn ^{:stratum 0} warn-potential-monolith
  "Log a warning when a plan may be under-decomposed — single task but
   multiple components or many files."
  [plan logger]
  (let [tasks (:plan/tasks plan [])
        components (->> tasks (keep :task/component) distinct)
        all-files (->> tasks (mapcat :task/exclusive-files) distinct)]
    (when (and (<= (count tasks) 1)
               (or (> (count components) 1)
                   (> (count all-files) 5)))
      (log/info logger :dag-orchestrator :plan/potential-monolith
                {:data {:task-count (count tasks)
                        :component-count (count components)
                        :file-count (count all-files)}}))))

(defn- ^{:stratum 0} task-defs->forest-shape
  "Adapt post-wiring task-defs (`:task/deps` vec) to the shape
   `dag-fan-in-tasks` reads (`:task/dependencies` vec), for the
   informational `:dag/multi-parent-detected` log."
  [task-defs]
  (mapv (fn [t]
          {:task/id (:task/id t)
           :task/dependencies (:task/deps t [])})
        task-defs))

(defn ^{:stratum 0} brick-exists-at
  "A predicate true for each brick directory, such as `components/canary`,
   present at git REF of the repository at REPO-ROOT. A path git cannot
   resolve there counts as absent."
  [repo-root ref]
  (fn [brick-dir]
    (zero? (:exit (merge-git/run-git repo-root "cat-file" "-e" (str ref ":" brick-dir))))))

(defn ^{:stratum 0} log-creator-deps!
  "Log the creator edges `add-creator-deps` ADDED, and at warn those it
   SKIPPED because they would close a cycle."
  [logger plan-id {:keys [added skipped]}]
  (when (seq added)
    (log/info logger :dag-orchestrator :dag/creator-deps-added
              {:data {:plan-id plan-id :added added}}))
  (when (seq skipped)
    (log/warn logger :dag-orchestrator :dag/creator-deps-cycle-skipped
              {:data {:plan-id plan-id :skipped skipped}})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} workflow-success [artifact metrics]
  {:success? true
   :artifact artifact
   :metrics (or metrics zero-metrics)})

(defn ^{:stratum 1} workflow-failure [error metrics]
  {:success? false
   :error error
   :metrics (or metrics zero-metrics)})

(defn ^{:stratum 1} plan-task->dag-task
  "Convert a single plan task to a DAG task with validated deps.
   `:task/deps` is a vector in the order a multi-parent merge hands the
   parents to git (spec §3.1): a vector of dependencies keeps the plan's
   declaration order; a set has none, so its normalized ids are sorted
   by `str`."
  [t valid-task-ids plan-id workflow-id context]
  (let [task-id (normalize-task-id (:task/id t))
        declared (:task/dependencies t [])
        dep-ids (cond->> (map normalize-task-id declared)
                  (set? declared) (sort-by str))]
    (cond-> {:task/id task-id
             :task/deps (validate-deps task-id dep-ids valid-task-ids
                                       (:logger context))
             :task/description (:task/description t)
             :task/type (:task/type t :implement)
             :task/acceptance-criteria (:task/acceptance-criteria t [])
             :task/context (merge {:parent-plan-id plan-id
                                   :parent-workflow-id workflow-id}
                                  (select-keys context [:llm-backend :artifact-store]))}
      (:task/component t)      (assoc :task/component (:task/component t))
      (:task/exclusive-files t) (assoc :task/exclusive-files (:task/exclusive-files t))
      (:task/stratum t)         (assoc :task/stratum (:task/stratum t))
      (:task/merge-strategy t)  (assoc :task/merge-strategy (:task/merge-strategy t)))))

(defn ^{:stratum 1} compute-max-level-width
  "Widest ready-batch across the plan's dependency graph, or the
   `:anomalies/dag-unschedulable` anomaly from `traverse-levels` when the
   graph can't be fully traversed.

   Normalizes :task/id / :task/dependencies before building the deps map
   the same way `plan->dag-tasks` does — a plan whose tasks mix
   string/UUID id representations must resolve identically here as it
   will once `plan->dag-tasks` normalizes it, or `traverse-levels` sees a
   dependency id that never matches a `completed` entry and misreports a
   perfectly schedulable plan as unschedulable."
  [tasks]
  (let [norm-task (fn [t] (-> t
                              (update :task/id normalize-task-id)
                              (update :task/dependencies (fn [d] (map normalize-task-id (or d []))))))
        norm-tasks (map norm-task tasks)
        result (-> norm-tasks
                   ((juxt #(map :task/id %) build-deps-map))
                   ((fn [[ids deps]] (traverse-levels ids deps))))]
    (if (anomaly/anomaly? result)
      result
      (:max-width result))))

(defn ^{:stratum 1} estimate-parallel-speedup [plan]
  (let [norm-task (fn [t] (-> t
                              (update :task/id normalize-task-id)
                              (update :task/dependencies (fn [d] (map normalize-task-id (or d []))))))
        tasks (map norm-task (:plan/tasks plan []))
        task-count (count tasks)
        deps-map (build-deps-map tasks)
        result (traverse-levels (map :task/id tasks) deps-map)]
    (if (anomaly/anomaly? result)
      {:parallelizable? false
       :task-count task-count
       :max-parallel 0
       :levels 0
       :estimated-speedup 1.0
       :anomaly result}
      (let [{:keys [levels max-width]} result]
        {:parallelizable? (> max-width 1)
         :task-count task-count
         :max-parallel max-width
         :levels levels
         :estimated-speedup (if (pos? levels) (float (/ task-count levels)) 1.0)}))))

(defn ^{:stratum 1} log-multi-parent-detected!
  "Emit an informational log (NOT an anomaly) when the plan has
   multi-parent tasks. v2 runs them via the merge path; the log
   surfaces plan shape on the dashboard so operators can see fan-in
   patterns without the orchestrator rejecting work."
  [logger plan task-defs]
  (let [multi-parent-tasks (dag/dag-fan-in-tasks (task-defs->forest-shape task-defs))]
    (when (seq multi-parent-tasks)
      (log/info logger :dag-orchestrator :dag/multi-parent-detected
                {:data {:plan-id (:plan/id plan)
                        :multi-parent-tasks multi-parent-tasks}}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} plan->dag-tasks
  "Convert PLAN's tasks to DAG tasks: validated deps, stratum auto-wiring,
   then a dependency on each brick's creator for every task that names a
   brick another task creates (`dag-plan-component-deps`). A brick counts
   as created when it is absent from the spec branch, the base every root
   task's worktree forks from. Last, each task gets the plan's tasks whose
   work its worktree does not hold (`dag-plan-other-tasks`)."
  [plan context]
  (let [tasks (:plan/tasks plan [])
        valid-task-ids (set (map (comp normalize-task-id :task/id) tasks))
        logger (or (:logger context) (log/create-logger {:min-level :info}))
        ctx (assoc context :logger logger)
        dag-tasks (mapv #(plan-task->dag-task % valid-task-ids (:plan/id plan) (:workflow-id context) ctx)
                        tasks)
        stratum-wired (wire-stratum-deps dag-tasks)
        existing-brick? (brick-exists-at (merge-git/host-repo-path context)
                                         (default-spec-branch context))
        creator-wired (component-deps/add-creator-deps stratum-wired existing-brick?)]
    (log-creator-deps! logger (:plan/id plan) creator-wired)
    (other-tasks/add-other-plan-tasks (:tasks creator-wired))))

;; Plan Analysis
(defn ^{:stratum 2} parallelizable-plan? [plan]
  (let [tasks (:plan/tasks plan [])]
    (when (> (count tasks) 1)
      (let [width (compute-max-level-width tasks)]
        (when-not (anomaly/anomaly? width)
          (> width 1))))))
