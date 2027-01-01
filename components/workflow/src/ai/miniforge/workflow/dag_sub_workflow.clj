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
(ns ai.miniforge.workflow.dag-sub-workflow
  "Per-task sub-workflow construction, split out of `dag-orchestrator`
   (rule 210 — a 1810-line namespace with a non-monotonic layer stack,
   miniforge#1317). Running the constructed sub-workflow to completion
   lives in the sibling `dag-task-execution` namespace — kept separate
   so this file's own base-branch-resolution → opts chain doesn't stack
   underneath execution's run→translate chain in one file.

   Each DAG task receives a full sub-workflow pipeline (explore → plan
   → implement → verify → ...) rather than just an implementer agent.
   The sub-workflow is derived from the parent workflow config, with
   the plan phase skipped (the plan already exists) and DAG execution
   disabled (to prevent infinite recursion). Owns building that
   sub-workflow's config/input/opts, including v1 single-parent and v2
   multi-parent base-branch resolution."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.workflow.dag-merge :as dag-merge]
   [ai.miniforge.workflow.dag-merge-anomaly :as merge-anomaly]
   [ai.miniforge.workflow.dag-merge-capsule-anomaly :as capsule-anomaly]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [ai.miniforge.workflow.dag-plan :as dag-plan]
   [ai.miniforge.workflow.dag-resume-branches :as resume-branches]
   [ai.miniforge.workflow.definition :as definition]
   [ai.miniforge.workflow.stop-signal :as stop-signal]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} run-environment-option-keys
  "The run's options (`:execution/opts`) a DAG task's sub-workflow takes as
   its own, so it acquires its environment the way the run acquired its
   own: the execution mode, the executor and runtime config that
   `acquire-execution-environment!` builds the executor from, and the
   repository URL a governed task's capsule clones its workspace from."
  [:execution-mode :executor-config :runtime-config :repo-url])

(defn- ^{:stratum 0} merge-parents
  "merge-parent-branches! for a multi-parent task, unless the run is
   stopped. The merge runs before the task's sub-workflow, so the run's
   cancel is bound here for the resolution agent's LLM calls
   (`llm/call-with-cancel-signal`), and the run's deadline, when it has
   one, for its git steps (`merge-git/*deadline-ms*`). A stop does not
   end a git step. A merge that ends under a stopped run is the task's
   stop: the cancel may have cut its resolution short."
  [context task-def]
  (let [control-state (:control-state context)
        stopped #(when (stop-signal/stopped? control-state)
                   (merge-anomaly/merge-stopped-anomaly (:task/id task-def)))]
    (or (stopped)
        (let [merged (llm/call-with-cancel-signal
                      #(stop-signal/stopped? control-state)
                      #(binding [merge-git/*deadline-ms* (get-in context [:execution/time-limit :deadline-ms])]
                         (dag-merge/merge-parent-branches! context task-def)))]
          (if-let [stop (stopped)]
            ;; The merge's own failure, if any, is kept for the operator.
            (cond-> stop (merge-anomaly/merge-error? merged) (assoc :merge/failure merged))
            merged)))))

(defn- ^{:stratum 0} unrecorded-parent
  "`parent-not-recorded-anomaly` for the first of task-def's deps that
   finished in an earlier attempt (CONTEXT's :pre-completed-ids) with no
   record the resume uses (`resume-branches/resume-records`) and no entry in the run's
   branch registry, or nil. A dep recorded with no branch (`{}`) is
   handled as a fresh run handles a parent with no branch."
  [context task-def]
  (let [registry (or (some-> (get context :dag/branch-registry) deref) (dag/create-branch-registry))
        earlier (get context :pre-completed-ids #{})
        recorded (resume-branches/resume-records context)]
    (when-let [dep (some #(when (and (contains? earlier %)
                                     (not (contains? recorded %))
                                     (nil? (dag/lookup-branch registry %)))
                            %)
                         (:task/deps task-def))]
      (merge-anomaly/parent-not-recorded-anomaly (:task/id task-def) dep))))

(defn- ^{:stratum 0} governed-task?
  "True when a task of the run in CONTEXT acquires a governed capsule: its
   sub-workflow takes the run's `:execution-mode` from `:execution/opts`
   (`run-environment-option-keys`), so this is the value its environment
   is acquired by, in every path that builds a DAG context."
  [context]
  (= :governed (get-in context [:execution/opts :execution-mode])))

(defn- ^{:stratum 0} governed-parents
  "The base of a governed multi-parent task, whose capsule merges its
   parents (`capsule-merge/merge-parents!`) instead of the host: dag/ok
   with `:branch`, the first parent's, and, when more than one parent is
   left once parents at the same commit are collapsed, `:merge-parents`,
   each parent's branch and the commit its task pushed, in dep order.
   Nothing is acquired when the run is stopped (`merge-stopped-anomaly`),
   when the task asks for a merge strategy other than the capsule's
   `:git-merge` (`strategy-unsupported-anomaly`), or when the run's branch
   registry holds no branch and commit for a dep
   (`parent-not-pushed-anomaly`, for the first such dep)."
  [context task-def]
  (let [registry (or (some-> (get context :dag/branch-registry) deref) (dag/create-branch-registry))
        deps (vec (:task/deps task-def))
        strategy (get task-def :task/merge-strategy :git-merge)
        unpushed (some (fn [dep]
                         (let [{:keys [branch commit-sha]} (dag/lookup-branch registry dep)]
                           (when-not (and branch commit-sha) dep)))
                       deps)]
    (cond
      (stop-signal/stopped? (:control-state context))
      (merge-anomaly/merge-stopped-anomaly (:task/id task-def))

      (not= :git-merge strategy)
      (assoc (merge-anomaly/strategy-unsupported-anomaly (:task/id task-def) strategy) :merge/supported #{:git-merge})

      unpushed
      (capsule-anomaly/parent-not-pushed-anomaly (:task/id task-def) unpushed)

      :else
      (let [parents (->> (dag/resolve-multi-parent-base registry deps)
                         :merge/parents
                         dag/collapse-duplicate-tips
                         :parents
                         (mapv #(select-keys % [:branch :commit-sha])))]
        (dag/ok (cond-> {:branch (:branch (first parents))}
                  (next parents) (assoc :merge-parents parents)))))))

(defn ^{:stratum 0} task-sub-workflow
  "Build a sub-workflow config for a single DAG task.

   Derives pipeline from the parent workflow, removing explore/plan phases
   (the plan already exists — we're executing it). Keeps :release so each
   DAG task produces its own PR. Strips :observe (parent handles monitoring)."
  [task-def context]
  (let [parent-workflow (:execution/workflow context)
        parent-pipeline (get parent-workflow :workflow/pipeline [])
        sub-phases (->> parent-pipeline
                        (remove #(#{:explore :plan :observe} (:phase %)))
                        vec)
        sub-pipeline (if (seq sub-phases)
                       sub-phases
                       [{:phase :implement} {:phase :release} {:phase :done}])]
    {:workflow/id (keyword (str "dag-task-" (:task/id task-def)))
     :workflow/version "2.0.0"
     :workflow/name (str "DAG sub-task: " (subs (str (:task/description task-def "task"))
                                                0 (min 60 (count (str (:task/description task-def "task"))))))
     :workflow/pipeline sub-pipeline}))

(defn- ^{:stratum 0} task-files-in-scope [task-def context]
  (or (not-empty (:task/exclusive-files task-def))
      (not-empty (get-in context [:execution/input :intent :scope]))))

(defn- ^{:stratum 0} resolve-task-base-branch
  "Look up the branch a zero- or single-dep task-def's scratch worktree
   should be forked from, as a branch name string. A multi-dep task-def
   forks off `merge-parents` instead; `dag/resolve-base-branch` throws on
   one.

   When `:dag/branch-registry` is absent on context (test scaffolding
   that didn't bother building one), behaves exactly as if an empty
   registry were on context — root tasks resolve to the spec branch,
   single-dep tasks fall back to the spec branch (defensive: scheduler
   ordering should prevent this in production). The previous
   'no-registry → omit :branch' path was deliberately removed: it
   reproduced the pre-chaining bug (every task forks off the same
   base), and there's no production caller that hits it — `execute-dag-loop`
   always installs a registry."
  [context task-def]
  (let [registry (some-> (get context :dag/branch-registry) deref)
        deps (vec (or (:task/deps task-def) []))
        default (dag-plan/default-spec-branch context)]
    (dag/resolve-base-branch (or registry (dag/create-branch-registry))
                             deps default)))

(def ^{:stratum 0} ^:private detached-spec-branch
  "The spec branch of a run launched from a detached checkout: the CLI
   reads the branch with `git rev-parse --abbrev-ref HEAD`, which prints
   \"HEAD\" when no branch is checked out. It names no branch, so it is
   never a PR base."
  "HEAD")

(defn- ^{:stratum 0} run-opens-prs?
  [context]
  (not (false? (get-in context [:execution/opts :create-pr?]))))

(defn- ^{:stratum 0} run-has-review-phase?
  [context]
  (boolean (some #(= :review (:phase %))
                 (definition/execution-pipeline (:execution/workflow context)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} task-sub-input
  "Build input map for a DAG task's sub-workflow.

   The task description becomes the spec description, and the task itself
   is passed as the plan (single-task plan) so the implement phase can
   pick it up directly. Includes task title and acceptance criteria for
   use by the release phase (PR title/body).

   The 2-arity form threads PR-provenance from the orchestrator context: a
   sub-task's PR frontmatter shares the parent RUN's id and spec path (so all
   PRs from one workflow map back to it), distinguished by :task/id.

   `:files-in-scope` is the task's own files, or, for a task that lists
   none, the parent spec's declared scope (`:intent :scope`). The review
   phase judges a task against this scope and fails without one."
  ([task-def] (task-sub-input task-def nil))
  ([task-def context]
   (cond-> {:title (:task/description task-def "Implement task")
            :description (:task/description task-def "Implement task")
            :task/type (:task/type task-def :implement)
            :task/acceptance-criteria (:task/acceptance-criteria task-def [])
            :task/id (:task/id task-def)
            ;; Provide the task as a single-task plan so the implement phase
            ;; receives it without needing another plan phase
            :plan/tasks [{:task/id (random-uuid)
                          :task/description (:task/description task-def "Implement task")
                          :task/type (:task/type task-def :implement)}]}
     (task-files-in-scope task-def context)
     (assoc :files-in-scope (task-files-in-scope task-def context))
     (:task/component task-def)
     (assoc :task/component (:task/component task-def))
     ;; The plan's tasks whose work this one's worktree does not hold: the
     ;; review phase reads them to tell a caller or writer still to come
     ;; from a missing one. The run must review its whole change before
     ;; any of it ships, so the gap still blocks there. When the tasks
     ;; open pull requests, their work ships first (and the canonical
     ;; workflow skips that review).
     (and (seq (:task/other-plan-tasks task-def))
          (not (run-opens-prs? context))
          (run-has-review-phase? context))
     (assoc :task/other-plan-tasks (:task/other-plan-tasks task-def))
     ;; PR provenance: parent run id + source spec, shared across the DAG's
     ;; PRs; :task/id (above) distinguishes them.
     (get-in context [:execution/input :spec/path])
     (assoc :spec/path (get-in context [:execution/input :spec/path]))
     ;; The spec's test command, test deadline and load deadline: each
     ;; task's verify phase and load gate read them from its own input.
     :always
     (merge (select-keys (:execution/input context)
                         [:spec/test-command :test-command
                          :spec/test-timeout-ms :test-timeout-ms
                          :spec/load-timeout-ms]))
     (get context :execution/id)
     (assoc :workflow/parent-id (get context :execution/id))
     ;; The parent's lineage, which outlives its attempt ids: the task's
     ;; release branch and PR are keyed on it.
     (get context :execution/origin-id)
     (assoc :workflow/origin-id (get context :execution/origin-id)))))

(defn- ^{:stratum 1} resolve-task-pr-base-branch
  "Branch a task's release PR should target (its base) — the dep's PUSHED
   branch, so a chained task's PR stacks on the parent's published branch.
   Distinct from `resolve-task-base-branch` (the local worktree fork point).
   Falls back to the spec branch for root / not-yet-released / multi-dep
   tasks. Returns a branch string, or nil when that spec branch is
   `detached-spec-branch`: the run has no branch to target, so its release
   uses the repository's default branch. Never an anomaly."
  [context task-def]
  (let [registry (some-> (get context :dag/branch-registry) deref)
        deps (vec (or (:task/deps task-def) []))
        default (dag-plan/default-spec-branch context)
        base (dag/resolve-pr-base-branch (or registry (dag/create-branch-registry))
                                         deps default)]
    (when-not (= detached-spec-branch base) base)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} task-sub-opts
  "Build execution opts for a DAG task's sub-workflow.

   Carries forward LLM backend and event stream from parent context.
   Disables DAG execution to prevent recursion and skips lifecycle events
   (parent workflow owns those).

   Carries the parent run's `:control-state` (installed on context by
   `execute-dag-loop`), so a pause or cancel aimed at the parent reaches
   the sub-workflow's runner at its next phase boundary. Without it the
   runner session creates a fresh control atom nothing can reach, and
   the task runs through release and opens its PR after a cancel.

   Carries the run's `:dag/test-run-slots` the same way, so every task's
   verify phase draws from the one limit on concurrent test runs, and its
   `:execution/time-limit` as `:run-time-limit`, so every task's run stops
   at the parent's deadline: a task's workflow (`task-sub-workflow`) sets
   no limit of its own, and the run's --max-time is not passed, so the
   task's run takes that deadline (`runner-time-limit/with-run-time-limit`).

   Carries the run's `:policy-packs` when it has the key, empty or not: the
   run can skip its own verify and review because the tasks' gates ran, so
   those gates evaluate the packs the run's would.

   When `task-def` is supplied, resolves its dependency to a persisted
   branch and passes it as `:branch` so the sub-workflow's
   `acquire-environment!` forks off that branch instead of the spec
   branch:
   - Zero deps or single-dep unregistered → spec branch (`:branch` set).
   - Single-dep registered → dep's branch (v1 chaining payoff;
     `:branch` set).
   - Multi-dep (v2), merge succeeds → the merged ref produced by
     `merge-parent-branches!` (`:branch` set).
   - A dep that finished in an earlier attempt of a resumed run and has
     no registry entry (`unrecorded-parent`) → `:dag/merge-anomaly`,
     whatever the task's deps and mode: its base is unknown.
   - Multi-dep in a governed run (`governed-task?`) → no host merge:
     `:branch` is the first parent's and `:workspace/merge-parents` lists
     every parent with the commit its task pushed, which the task's
     capsule merges when it is acquired (`governed-parents`). A merge
     error there fails the acquisition (`execute-single-task`). A parent
     with no pushed commit recorded gives `:dag/merge-anomaly`.
   - Multi-dep (v2), merge produces a typed anomaly (conflict /
     unrelated histories / branch unresolvable / strategy unsupported,
     or `:anomalies/dag-merge-stopped` for a run cancelled before or
     during the merge) → `:branch` is OMITTED and the anomaly is surfaced via
     `:dag/merge-anomaly` on opts. `run-mini-workflow` checks for this
     and short-circuits with a structured failure rather than running a
     doomed sub-workflow against a stale base.

   `:create-pr?` is the run's own (`:execution/opts`): a run started
   without PRs opens none for its tasks either. Unset, every task opens
   its PR. Either way a dependent forks from its parent's local branch.

   The single-arity form `(task-sub-opts context)` is for callers that
   don't yet thread task-def (kept for compatibility with the
   workflow-runner adapter). It does NOT pass `:branch`.

   IMPORTANT: Does NOT pass the parent's executor, environment-id, or
   worktree-path. Each sub-workflow acquires its own isolated environment
   via run-pipeline's acquire-execution-environment!. This prevents:
   - Concurrent sub-workflows from writing to the same directory
   - Stale/broken files from previous runs polluting the release commit
   - Pre-commit hooks picking up unrelated changes from sibling tasks
   It does pass the run's `run-environment-option-keys`, so that
   environment is of the run's execution mode and runtime config, and a
   governed task's capsule clones the run's repository. A run whose opts
   carry no `:repo-url` cloned from its input's
   (`runner-preparation/acquire-environment`), so its task takes that one.
   A governed task's host worktree is cut from the run's spec branch
   (`dag-plan/default-spec-branch`), given as `:host-base-branch`: its
   parents' branches live in their capsules (`governed-environment`)."
  ([context]
   (task-sub-opts context nil))
  ([context task-def]
   (let [deps (vec (or (:task/deps task-def) []))
         unrecorded (when task-def (unrecorded-parent context task-def))
         base-result (cond
                       (nil? task-def)
                       nil

                       unrecorded
                       unrecorded

                       (and (dag/multi-parent? deps) (governed-task? context))
                       (governed-parents context task-def)

                       (dag/multi-parent? deps)
                       (merge-parents context task-def)

                       :else
                       ;; Single-parent path returns a branch string for
                       ;; 0/1-dep tasks; lift to dag/ok so downstream
                       ;; branching has a single shape (success → dag/ok,
                       ;; failure → anomaly map).
                       (dag/ok {:branch (resolve-task-base-branch context task-def)}))
         resolved-branch (when (and base-result (dag/ok? base-result))
                           (:branch (:data base-result)))
         merge-parents (when (and base-result (dag/ok? base-result))
                         (:merge-parents (:data base-result)))
         ;; The PR base is the dep's PUSHED branch (a chained task stacks on
         ;; the parent's published mf/... branch), NOT the local worktree
         ;; fork point above. Root tasks resolve to the spec branch → base
         ;; unchanged, or to none when a detached checkout's spec branch is
         ;; "HEAD". The release-executor fetches this and degrades to the
         ;; default if it can't be fetched.
         ;; Only for an actual task (DAG path). The single-arity
         ;; `(task-sub-opts context)` passes task-def=nil (adapter / non-DAG
         ;; callers) — leave :release/base-branch unset there so the release
         ;; phase keeps its default-branch behavior (no forced override/fetch).
         pr-base-branch (when task-def (resolve-task-pr-base-branch context task-def))
         repo-path (get-in context [:execution/opts :repo-path])
         input-repo-url (when-not (contains? (:execution/opts context) :repo-url)
                          (get-in context [:execution/input :repo-url]))
         merge-anomaly (when (merge-anomaly/merge-error? base-result) base-result)
         task-reader (get-in context [:execution/opts :repair-memory/task-read?])
         base-opts (merge (select-keys (:execution/opts context) run-environment-option-keys)
                          {:disable-dag-execution true
                           :skip-lifecycle-events true
                           :quiet (boolean (get-in context [:execution/opts :quiet]))
                           :create-pr? (run-opens-prs? context)})]
     (cond-> base-opts
       ;; A local task starts a separate history. Its reader must check
       ;; that task's own scope on each request, including the attempt ID.
       (and (= :local (:execution/mode context))
            (= :local (get base-opts :execution-mode :local))
            (some? (:task/id task-def)) (fn? task-reader))
       (assoc :repair-memory/read? task-reader)
       ;; Child runs checkpoint under the parent's root, not whatever the
       ;; merged config resolves in the child process — one run tree, one
       ;; root, so per-run tooling (gap ledger aggregation, bench arm
       ;; partitioning) sees parent and DAG children together.
       (:execution/checkpoint-root context)
       (assoc :checkpoint/root (:execution/checkpoint-root context))
       (:llm-backend context)      (assoc :llm-backend (:llm-backend context))
       (:event-stream context)     (assoc :event-stream (:event-stream context))
       (get-in context [:execution/opts :event-stream])
       (assoc :event-stream (get-in context [:execution/opts :event-stream]))
       (:control-state context) (assoc :control-state (:control-state context))
       (:dag/test-run-slots context) (assoc :dag/test-run-slots (:dag/test-run-slots context))
       ;; The task's run takes the parent's deadline (N11 §2.2), so it
       ;; and any capsule it acquires stop at it.
       (:execution/time-limit context) (assoc :run-time-limit (:execution/time-limit context))
       (contains? context :policy-packs) (assoc :policy-packs (:policy-packs context))
       ;; Without it the task's worktree is cut from the process's working directory.
       repo-path       (assoc :repo-path repo-path)
       input-repo-url  (assoc :repo-url input-repo-url)
       resolved-branch (assoc :branch resolved-branch)
       merge-parents   (assoc :workspace/merge-parents merge-parents)
       (and task-def (governed-task? context))
       (assoc :host-base-branch (dag-plan/default-spec-branch context))
       pr-base-branch  (assoc :release/base-branch pr-base-branch)
       merge-anomaly  (assoc :dag/merge-anomaly merge-anomaly)))))
