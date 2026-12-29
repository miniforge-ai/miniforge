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
(ns ai.miniforge.dag-executor.interface
  "Public task-workflow DAG API: dependency scheduling, budgets, checkpoints
   and pluggable execution backends. Nodes run to profile-defined terminal success."
  (:require
   [ai.miniforge.dag-executor.branch-registry :as branch-registry]
   [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
   [ai.miniforge.dag-executor.command-config :as command-config]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.dag-executor.scratch-commit :as scratch-commit]
   [ai.miniforge.dag-executor.state-profile :as state-profile]
   [ai.miniforge.dag-executor.state :as state]
   [ai.miniforge.dag-executor.parallel :as parallel]
   [ai.miniforge.dag-executor.scheduler :as scheduler]
   [ai.miniforge.dag-executor.executor :as executor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.protocols.impl.runtime.selector :as selector]
   [ai.miniforge.dag-executor.protocols.impl.worktree :as worktree-impl]
   [ai.miniforge.dag-executor.protocols.impl.worktree.registry :as worktree-registry]
   [ai.miniforge.dag-executor.scratch-gc-queue :as scratch-gc-queue]
   [ai.miniforge.dag-executor.workspace :as workspace]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} command-config-key-patterns
  "The git config keys that make git or git-lfs run a program, or load
   config that can, as regexes over the whole key as `git config --list`
   gives it: config/dag-executor/command-config-keys.edn."
  command-config/key-patterns)

;; Result helpers (re-exports)
(def ^{:stratum 0} ok
  "Create a success result.
   Example: (ok {:task-id id :status :merged})"
  result/ok)

(def ^{:stratum 0} err
  "Create an error result.
   Example: (err :task-not-found \"Task xyz not found\" {:task-id \"xyz\"})"
  result/err)

(def ^{:stratum 0} ok?
  "Check if a result is successful."
  result/ok?)

(def ^{:stratum 0} err?
  "Check if a result is an error."
  result/err?)

(def ^{:stratum 0} unwrap
  "Extract data from an ok result, throw if error."
  result/unwrap)

(def ^{:stratum 0} unwrap-or
  "Extract data from an ok result, or return default if error."
  result/unwrap-or)

(def ^{:stratum 0} unwrap-anomaly
  "Extract data from an ok result; for an error, a :fault anomaly carrying
   its message, code and data."
  result/unwrap-anomaly)

;; Workspace primitives
(def ^{:stratum 0} ls-remote-sha
  "Parse `git ls-remote` stdout and return the SHA for exactly
   `refs/heads/<branch>`, or nil when no such line exists.

   Each line is tab-separated: `<sha>\\t<ref>`. Only a line whose ref column
   is EXACTLY `(str \"refs/heads/\" branch)` is returned; a ref that merely
   ends with that pattern (e.g. `refs/heads/x/refs/heads/<branch>`) is
   ignored, and so is an exact line with an empty sha. Empty or nil output
   returns nil.

   Example:
     (ls-remote-sha \"abc123\\trefs/heads/main\\n\" \"main\") ;=> \"abc123\""
  workspace/ls-remote-sha)

;; Git config keys that run a program
(def ^{:stratum 0} command-config-keys
  "Regexes over a whole git config key, lowercase, one per kind of key
   that makes git run a program or load config that can
   (`command-config/key-patterns`): the keys the host git guard watches."
  command-config/key-patterns)

;; Railway-binding macro
;; (.cursor/rules/languages/clojure-railway-binding.mdc — dewey 211)
(defmacro ^{:stratum 0} when-let-ok
  "Sequentially bind each symbol, or destructuring form, to its
   expression's value. If any expression returns a non-ok DAG result
   (i.e. `(not (ok? value))`), short-circuit and return that value as the
   form's value. If every binding produces an ok result, evaluate `body`
   with all bindings in scope and return its value.

   Replaces nested `(if-not (dag/ok? r) r (let [next-r ...] ...))`
   chains with a flat binding vector — see the per-codebase rule:
   `.cursor/rules/languages/clojure-railway-binding.mdc` (dewey 211).

   Example:

     (dag/when-let-ok [a (step-1)
                       b (step-2 a)
                       c (step-3 b)]
       (dag/ok {:result c}))

   Expands to (conceptually):

     (let [a (step-1)]
       (if-not (dag/ok? a) a
         (let [b (step-2 a)]
           (if-not (dag/ok? b) b
             (let [c (step-3 b)]
               (if-not (dag/ok? c) c
                 (dag/ok {:result c})))))))"
  [bindings & body]
  (when-not (vector? bindings)
    (throw (IllegalArgumentException. "when-let-ok requires a binding vector")))
  (when-not (even? (count bindings))
    (throw (IllegalArgumentException. "when-let-ok requires an even number of binding forms")))
  (let [pairs (partition 2 bindings)]
    (reduce
     (fn [acc [binding expr]]
       ;; Checked under a name of its own: a destructuring form read back as
       ;; an expression is a new map, not the result.
       `(let [value# ~expr]
          (if (ai.miniforge.dag-executor.result/ok? value#)
            (let [~binding value#]
              ~acc)
            value#)))
     `(do ~@body)
     (reverse pairs))))

;; Task workflow state
(def ^{:stratum 0} build-state-profile
  "Build a custom state profile map."
  state-profile/build-profile)

(def ^{:stratum 0} build-state-profile-provider
  "Build a state-profile provider from profile definitions or resource-path entries."
  state-profile/build-provider)

(defn ^{:stratum 0} resolve-state-profile
  "Resolve a state profile keyword or inline map.

   With one argument, resolves against the kernel provider.
   With two arguments, resolves against the supplied provider."
  ([profile]
   (state-profile/resolve-profile profile))
  ([provider profile]
   (state-profile/resolve-profile provider profile)))

(defn ^{:stratum 0} available-state-profile-ids
  "List the state profile ids exposed by the kernel provider or a supplied provider."
  ([] (state-profile/available-profile-ids))
  ([provider] (state-profile/available-profile-ids provider)))

(def ^{:stratum 0} task-statuses
  "Valid task workflow statuses for the kernel default profile."
  state/task-statuses)

(def ^{:stratum 0} terminal-statuses
  "Terminal statuses for the kernel default profile."
  state/terminal-statuses)

(def ^{:stratum 0} run-statuses
  "Valid DAG run statuses: :pending :running :paused :completed :failed :partial"
  state/run-statuses)

(defn ^{:stratum 0} create-task-state
  "Create initial task workflow state.

   Arguments:
   - task-id: UUID of the task
   - deps: Set of task IDs this task depends on

   Options:
   - :max-fix-iterations - Max fix attempts (default 5)
   - :max-ci-retries - Max CI retry attempts (default 3)
   - :state-profile-provider - Provider map for keyword profile lookup

   Example:
     (create-task-state (random-uuid) #{parent-task-id}
                        :max-fix-iterations 3)"
  [task-id deps & opts]
  (apply state/create-task-state task-id deps opts))

(defn ^{:stratum 0} create-run-state
  "Create initial DAG run state.

   Arguments:
   - dag-id: UUID of the DAG definition
   - tasks: Map of task-id -> TaskWorkflowState

   Options:
   - :budget - Budget constraints map with :max-tokens :max-cost-usd :max-duration-ms
   - :state-profile-provider - Provider map for keyword profile lookup

   Example:
     (create-run-state dag-id
                       {task-a-id task-a task-b-id task-b}
                       :budget {:max-tokens 1000000 :max-cost-usd 50.0})"
  [dag-id tasks & opts]
  (apply state/create-run-state dag-id tasks opts))

(def ^{:stratum 0} create-run-atom
  "Create an atom containing run state for mutable operations."
  state/create-run-atom)

(def ^{:stratum 0} terminal?
  "Check if a status is terminal (no further transitions)."
  state/terminal?)

(def ^{:stratum 0} valid-transition?
  "Check if a state transition is valid."
  state/valid-transition?)

;; State transitions
(def ^{:stratum 0} transition-task!
  "Atomically transition a task to a new status within a run atom.
   Returns result with updated run state or error.

   Example:
     (transition-task! run-atom task-id :implementing logger)"
  state/transition-task!)

(def ^{:stratum 0} mark-merged!
  "Atomically mark a task as merged in a run atom.

   Example:
     (mark-merged! run-atom task-id logger)"
  state/mark-merged!)

(def ^{:stratum 0} mark-completed!
  "Atomically mark a task as completed in a run atom using the run profile's
   success terminal status."
  state/mark-completed!)

(def ^{:stratum 0} mark-failed!
  "Atomically mark a task as failed in a run atom.

   Example:
     (mark-failed! run-atom task-id {:reason :ci-failed} logger)"
  state/mark-failed!)

(def ^{:stratum 0} update-task!
  "Atomically update a task within a run atom.

   Example:
     (update-task! run-atom task-id #(assoc % :task/pr pr-info) logger)"
  state/update-task!)

(def ^{:stratum 0} update-metrics!
  "Atomically update run metrics.

   Example:
     (update-metrics! run-atom {:total-tokens 1000 :total-cost-usd 0.05} logger)"
  state/update-metrics!)

;; State queries
(def ^{:stratum 0} ready-tasks
  "Get all tasks that are ready to start (dependencies satisfied).
   Returns set of task IDs.

   Example:
     (ready-tasks @run-atom)  ; => #{task-a-id task-b-id}"
  state/ready-tasks)

(def ^{:stratum 0} running-tasks
  "Get all tasks currently in progress (not pending, not terminal).
   Returns set of task IDs."
  state/running-tasks)

(def ^{:stratum 0} blocked-tasks
  "Get all tasks blocked on dependencies.
   Returns map of task-id -> set of blocking task IDs."
  state/blocked-tasks)

(def ^{:stratum 0} all-terminal?
  "Check if all tasks are in terminal states."
  state/all-terminal?)

(def ^{:stratum 0} compute-run-status
  "Compute the appropriate run status based on task states.
   Returns :completed :partial :failed or :running."
  state/compute-run-status)

;; Parallelism and resource locks
(def ^{:stratum 0} create-lock-pool
  "Create a lock pool for managing concurrent resource access.

   Options:
   - :max-repo-writes - Max concurrent repo writes (default 1 for safety)
   - :max-worktrees - Max concurrent worktrees (default 4)

   Example:
     (create-lock-pool :max-repo-writes 1 :max-worktrees 8)"
  parallel/create-lock-pool)

(def ^{:stratum 0} acquire-repo-write!
  "Acquire exclusive repo write lock.
   Blocks until lock is available or timeout.

   Example:
     (acquire-repo-write! lock-pool task-id 30000 logger)"
  parallel/acquire-repo-write!)

(def ^{:stratum 0} release-repo-write!
  "Release repo write lock."
  parallel/release-repo-write!)

(def ^{:stratum 0} acquire-file-locks!
  "Acquire locks on specific files.
   Returns error if any files are already locked by another holder.

   Example:
     (acquire-file-locks! lock-pool task-id [\"src/foo.clj\"] logger)"
  parallel/acquire-file-locks!)

(def ^{:stratum 0} release-file-locks!
  "Release file locks for a holder."
  parallel/release-file-locks!)

(def ^{:stratum 0} acquire-worktree!
  "Acquire a worktree slot for isolated task execution.

   Example:
     (acquire-worktree! lock-pool task-id 60000 logger)"
  parallel/acquire-worktree!)

(def ^{:stratum 0} release-worktree!
  "Release a worktree slot."
  parallel/release-worktree!)

(def ^{:stratum 0} release-all-locks!
  "Release all locks held by a task (cleanup on completion/failure)."
  parallel/release-all-locks!)

(def ^{:stratum 0} available-capacity
  "Get available capacity for parallel execution.
   Returns {:repo-write-available n :worktree-available n :current-file-locks n}"
  parallel/available-capacity)

(def ^{:stratum 0} select-parallel-batch
  "Select a batch of tasks that can run in parallel.
   Given ready tasks, returns subset that don't conflict with each other."
  parallel/select-parallel-batch)

;; Scheduler
(def ^{:stratum 0} create-scheduler-context
  "Create context for the scheduling loop.

   Options:
   - :logger - Logger instance
   - :lock-pool - Lock pool (created if not provided)
   - :max-parallel - Max parallel tasks (default 4)
   - :checkpoint-interval-ms - Checkpoint interval (default 60000)
   - :execute-task-fn - Function (fn [task-id context] -> result)
   - :handle-pr-event-fn - Function (fn [event context] -> result)

   Example:
     (create-scheduler-context
       :logger my-logger
       :max-parallel 4
       :execute-task-fn my-executor)"
  scheduler/create-scheduler-context)

(def ^{:stratum 0} handle-task-event
  "Handle an event from the PR lifecycle controller.
   Updates task state based on the event type.

   Event actions: :pr-opened :ci-passed :ci-failed :review-approved
                  :review-changes-requested :fix-pushed :merge-ready
                  :merged :merge-failed

   Example:
     (handle-task-event run-atom
                        {:event/action :ci-passed :event/task-id task-id}
                        context)"
  scheduler/handle-task-event)

(def ^{:stratum 0} run-scheduler
  "Run the scheduler loop until completion or pause.

   Arguments:
   - run-atom: Atom containing run state
   - context: Scheduler context from create-scheduler-context

   Options:
   - :poll-interval-ms - Sleep between iterations (default 1000)
   - :on-iteration - Callback (fn [iteration-result]) for each iteration
   - :on-event - Callback (fn [event]) for task events

   Returns final run state.

   Example:
     (run-scheduler run-atom context
                    :poll-interval-ms 500
                    :on-iteration println)"
  scheduler/run-scheduler)

(def ^{:stratum 0} pause-scheduler
  "Signal the scheduler to pause at the next safe point."
  scheduler/pause-scheduler)

(def ^{:stratum 0} resume-scheduler
  "Resume a paused scheduler run."
  scheduler/resume-scheduler)

(def ^{:stratum 0} schedule-iteration
  "Perform one iteration of the scheduling loop.
   Useful for testing or custom scheduling logic.

   Returns {:continue? bool :run-state state :dispatched [task-ids]}"
  scheduler/schedule-iteration)

;; Execution backends (K8s, Docker, Worktree)
(def ^{:stratum 0} TaskExecutor
  "Protocol for pluggable task execution backends.
   Implementations: KubernetesExecutor, DockerExecutor, WorktreeExecutor"
  executor/TaskExecutor)

(def ^{:stratum 0} create-executor-registry
  "Create a registry of available executors.

   Arguments:
   - config: Configuration map with executor-specific settings
     {:kubernetes {:namespace string :image string}
      :docker {:image string :network string}
      :worktree {:base-path string :max-concurrent int}}

   Returns map of executor-type -> executor instance."
  executor/create-executor-registry)

(def ^{:stratum 0} select-executor
  "Select the best available executor from a registry.
   Tries: kubernetes -> docker -> worktree (fallback).

   Options:
   - :preferred - Preferred executor type to try first"
  executor/select-executor)

(def ^{:stratum 0} create-kubernetes-executor
  "Create a TaskExecutor for create-only Kubernetes capsule Jobs. Accepts a config map:
   :namespace, :image and :kubectl-path select the target and CLI. Packaged defaults
   use namespace default and image docker.io/library/alpine:latest.
   :resources/timeout-seconds sets the positive signed-64-bit capsule lifetime
   (default 3600); a task may override it under its :resources map. Under a
   run's deadline (env-config :deadline-ms) the lifetime is the time left,
   or the task's or this config's timeout when that is sooner; the packaged
   3600 applies only when the run has no deadline and neither is set.
   :kubernetes/creation-request-timeout-ms sets the HTTP timeout and shared encoding,
   native submission/capture and receipt-admission deadline (30000). Synchronous
   encoding/parsing is not preempted; an elapsed budget cannot admit the result.
   :kubernetes/pod-ready-timeout-ms bounds total
   local readiness (120000); :kubernetes/pod-ready-poll-interval-ms sets polling (2000).
   These millisecond settings must be integers in 1..Integer/MAX_VALUE.
   Invalid budgets return an unavailable executor whose operations return the
   configuration error without provider I/O. Successful acquisition retains the
   Job UID/creation resource version and verified Pod UID/observed resource version.
   These identity snapshots do not establish full-stop containment."
  executor/create-kubernetes-executor)

(def ^{:stratum 0} create-docker-executor
  "Create a Docker executor for task isolation via containers."
  executor/create-docker-executor)

(def ^{:stratum 0} create-worktree-executor
  "Create a worktree executor (fallback, no container isolation)."
  executor/create-worktree-executor)

(defn ^{:stratum 0} executor-type
  "Get the type of an executor (:kubernetes, :docker, :worktree)."
  [exec]
  (executor/executor-type exec))

(defn ^{:stratum 0} executor-available?
  "Check if an executor backend is available.
   Returns result with {:available? bool :reason string}"
  [exec]
  (executor/available? exec))

(defn ^{:stratum 0} acquire-environment!
  "Acquire an isolated execution environment for a task.

   Arguments:
   - executor: TaskExecutor instance
   - task-id: UUID identifying the task
   - config: Environment configuration
     {:repo-url string :branch string :env map :resources map}

   Returns result with environment record."
  [exec task-id config]
  (executor/acquire-environment! exec task-id config))

(defn ^{:stratum 0} release-environment!
  "Release and cleanup an execution environment."
  [exec environment-id]
  (executor/release-environment! exec environment-id))

(defn ^{:stratum 0} executor-execute!
  "Execute a command in an environment.

   Arguments:
   - executor: TaskExecutor instance
   - environment-id: ID from acquire-environment!
   - command: Command to execute (string or vector)
   - opts: {:timeout-ms long :env map :capture-output? bool}

   Returns result with {:exit-code int :stdout string :stderr string}"
  [exec environment-id command opts]
  (executor/execute! exec environment-id command opts))

(def ^{:stratum 0} execute!
  "Execute a command in an environment (alias for executor-execute!).
   See executor-execute! for full documentation."
  executor/execute!)

(def ^{:stratum 0} exec-argv
  "The host argv that runs a command in an environment as execute! does,
   for a caller that runs the process itself. See
   `protocols.executor/exec-argv`."
  executor/exec-argv)

(def ^{:stratum 0} copy-to!
  "Copy a host file into an environment: [executor environment-id
   local-path remote-path] -> result with {:copied-bytes long}."
  executor/copy-to!)

(def ^{:stratum 0} persist-workspace!
  "Persist workspace state from an execution environment."
  executor/persist-workspace!)

(def ^{:stratum 0} restore-workspace!
  "Restore workspace state into an execution environment."
  executor/restore-workspace!)

(def ^{:stratum 0} write-session-files!
  "Write an agent session's config files read-only into an environment:
   [executor environment-id session-id {file-name content}] -> result with
   {:dir path-in-environment}. See `protocols.executor/write-session-files!`."
  executor/write-session-files!)

(def ^{:stratum 0} remove-session-files!
  "Remove an agent session's config files from an environment."
  executor/remove-session-files!)

(def ^{:stratum 0} capsule-session-mount
  "Where session files are mounted, read-only, in every task capsule."
  capsule-paths/session-mount)

(def ^{:stratum 0} capsule-home
  "HOME in every task capsule: writable scratch space."
  capsule-paths/home)

(def ^{:stratum 0} with-environment
  "Execute a function within an acquired environment.
   Automatically acquires and releases the environment.

   Example:
     (with-environment executor task-id {:branch \"main\"}
       (fn [env]
         (executor-execute! executor (:environment-id env)
                            \"make test\" {})))"
  executor/with-environment)

(def ^{:stratum 0} clone-and-checkout!
  "Clone a repository and checkout a branch in the environment."
  executor/clone-and-checkout!)

(def ^{:stratum 0} prepare-runtime-executor!
  "Create an OCI-CLI executor on the selected container runtime (explicit
   :runtime-kind, else auto-probe — Podman first). Images are ensured by
   default; :ensure-image? false skips that step. Returns
   {:executor OciCliExecutor :image-result Result|nil
   :runtime <selection summary>} or error Result; :image-result is nil when
   image preparation is skipped."
  executor/prepare-runtime-executor!)

(def ^{:stratum 0} prepare-docker-executor!
  "Create a Docker executor, ensuring images by default. This is the
   Docker-explicit variant; :ensure-image? false skips image preparation.
   Product paths should prefer the
   runtime-agnostic `prepare-runtime-executor!` and let selection pick
   the runtime. Returns {:executor OciCliExecutor :image-result Result|nil
   :runtime <selection summary>} or error Result; :image-result is nil when
   image preparation is skipped."
  executor/prepare-docker-executor!)

(def ^{:stratum 0} ensure-image!
  "Ensure a task runner image exists, building if necessary.
   (ensure-image! docker-path :minimal) -> Result"
  executor/ensure-image!)

(def ^{:stratum 0} task-runner-images
  "Pre-defined task runner images (:minimal :clojure)."
  executor/task-runner-images)

;; Runtime adapter (N11-delta) — descriptor / registry / selection
(def ^{:stratum 0} select-runtime
  "Resolve a runtime descriptor from config + host state per N11-delta §3.

   Returns a result map. On success, :data carries:
     {:descriptor       <runtime descriptor>
      :kind             <:docker | :podman | ...>
      :selection        :explicit | :auto-probe
      :runtime-version  <string>
      :probed           [<per-kind summary>] (auto-probe only)}

   On failure, :error :code is one of:
     :runtime/explicit-unsupported     (the named kind is not :supported?)
     :runtime/explicit-unavailable     (named kind probe failed)
     :runtime/none-available           (auto-probe found nothing)
     :runtime/executable-requires-kind (:executable/:docker-path override
                                        without an explicit :runtime-kind)"
  selector/select-runtime)

(def ^{:stratum 0} runtime-probe-order
  "Auto-probe order applied when :runtime-kind is not configured."
  selector/probe-order)

(defn ^{:stratum 0} runtime-known-kinds
  "Set of all runtime kinds the registry knows about."
  []
  (registry/known-kinds))

(defn ^{:stratum 0} runtime-supported-kinds
  "Set of runtime kinds the executor can construct a working descriptor for."
  []
  (registry/supported-kinds))

(defn ^{:stratum 0} runtime-info
  "Probe a descriptor for availability and version. Returns
   {:available? bool :runtime-version str | :reason str}."
  [descriptor]
  (descriptor/runtime-info descriptor))

(defn ^{:stratum 0} runtime-executable
  "Return the resolved CLI binary for a descriptor."
  [descriptor]
  (descriptor/executable descriptor))

(defn ^{:stratum 0} runtime-kind
  "Return the runtime kind keyword for a descriptor."
  [descriptor]
  (descriptor/kind descriptor))

;; Per-task branch registry — wires DAG dependency edges to scratch-worktree
;; bases so a task's agent sees its dependency's persisted output instead of
;; the spec branch. See branch_registry.clj for the design rationale.
(def ^{:stratum 0} create-branch-registry
  "Build an empty branch registry — `task-id → branch-info`."
  branch-registry/create-registry)

(def ^{:stratum 0} register-branch
  "Pure-data: associate `branch-info` with `task-id` in a registry value.
   The atom that holds the registry lives in the orchestrator; mutation
   happens via `(swap! reg register-branch ...)` at the call site."
  branch-registry/register-branch)

(def ^{:stratum 0} lookup-branch
  "Look up a task's persisted branch-info, or nil when unknown."
  branch-registry/lookup-branch)

(def ^{:stratum 0} resolve-base-branch
  "Decide a root or single-parent task's scratch base: the dep's branch when
   there's exactly one registered, the default branch on zero deps or an
   unregistered single dep. Throws IllegalArgumentException on a multi-dep
   task, which forks off `merge-parent-branches!`'s merge; check
   [[multi-parent?]] first."
  branch-registry/resolve-base-branch)

(def ^{:stratum 0} resolve-pr-base-branch
  "Decide a downstream task's RELEASE PR base: the dep's PUSHED branch
   (`:pr-branch`), so a chained task's PR stacks on the parent's published
   branch. Falls back to the default branch for root / not-yet-released /
   multi-dep tasks. Distinct from resolve-base-branch (local worktree fork)."
  branch-registry/resolve-pr-base-branch)

(def ^{:stratum 0} dag-fan-in-tasks
  "Plan-shape report over plan task maps (`:task/id`, `:task/dependencies`):
   every task declaring more than one dependency, as
   `{:task/id :dep-count :dependencies}` in plan order; empty for a forest.
   Informational, for plan-quality reporting — a multi-parent task runs
   from a merge of its parents' branches, so nothing is rejected."
  branch-registry/fan-in-tasks)

;; Multi-parent base resolution primitives (v2)
;; Pure-data inputs to the orchestrator's git-using `merge-parent-branches!`.
;; See I-DAG-MULTI-PARENT-MERGE.md §3.2.
(def ^{:stratum 0} multi-parent?
  "True when a task's `:task/dependencies` declares more than one entry.
   Callers gate on this before choosing between [[resolve-base-branch]]
   (single-parent fast path, returns a string) and
   [[resolve-multi-parent-base]] (returns the v2 ordered-parents shape)."
  branch-registry/multi-parent?)

(def ^{:stratum 0} resolve-multi-parent-base
  "Build the ordered, SHA-pinned parent list for a multi-parent task.
   Returns `{:merge/parents [{:task/id :branch :commit-sha :order}]}` in
   declaration order. The orchestrator's git layer is responsible for
   ancestor collapse (`merge-base --is-ancestor`); this returns the
   pre-collapse list. Uses the `:commit-sha` key to match the existing
   workspace/registry plumbing."
  branch-registry/resolve-multi-parent-base)

(def ^{:stratum 0} collapse-duplicate-tips
  "Drop later parents whose `:commit-sha` matches an earlier parent's
   `:commit-sha`. Returns
   `{:parents [...] :collapsed [{:dropped :duplicate-of}]}`."
  branch-registry/collapse-duplicate-tips)

(def ^{:stratum 0} compute-merge-input-key
  "Deterministic idempotency hash from `[task-id, strategy, ordered
   parent SHAs]`. Used to name the merge ref under
   `refs/miniforge/dag-base/<run-id>/<task-id>/<input-key>`."
  branch-registry/compute-input-key)

;; Scratch-commit operations — lightweight git-object-store snapshots
(def ^{:stratum 0} scratch-ref-name
  "Return the fully-qualified scratch ref name for a workflow.

   Example:
     (scratch-ref-name \"wf-abc123\")
     ;=> \"refs/miniforge/scratch/wf-abc123\""
  scratch-commit/scratch-ref-name)

(def ^{:stratum 0} scratch-commit!
  "Snapshot a single file into the workflow's scratch ref without touching
   the parent repo's working tree or index.

   Arguments:
   - parent-repo-path  Absolute path to the parent git repository
   - workflow-id       Workflow identifier used as the ref suffix
   - phase             Free-form phase label (e.g. \"implement\", \"verify\")
   - file-path         Absolute path to the file to snapshot

   Returns result/ok with {:commit-sha :ref :workflow-id :phase :file-path}
   or result/err with :code :scratch-commit/<reason>."
  scratch-commit/scratch-commit!)

(def ^{:stratum 0} list-scratch-commits
  "Return a vector of commit-metadata maps for a workflow's scratch ref,
   newest first.

   Each map contains :commit-sha :message :timestamp-epoch :workflow-id.
   Returns an empty vector when the ref does not exist."
  scratch-commit/list-scratch-commits)

(def ^{:stratum 0} gc-scratch-refs!
  "Delete scratch refs whose tip commit is older than `max-age-days` days.

   max-age-days=0 deletes all scratch refs immediately (useful for cleanup).

   Returns result/ok {:deleted [ref-names] :retained int}."
  scratch-commit/gc-scratch-refs!)

;; Worktree lifecycle registry and file-write hook
(def ^{:stratum 0} get-worktree-registry
  "Return a snapshot of the current worktree lifecycle registry.

   Each entry is keyed by workflow-id and contains:
     :scratch-ref    String ref name under refs/miniforge/scratch/<workflow-id>
     :worktree-path  Absolute path to the scratch worktree
     :created-at     Epoch ms when the worktree was acquired
     :status         :active (worktree present) or :released (worktree removed)
     :released-at    Epoch ms of release (only present when :status :released)"
  worktree-registry/get-worktree-registry)

(def ^{:stratum 0} register-worktree-entry!
  "Register a new worktree entry in the lifecycle registry.

   Called automatically by the WorktreeExecutor's acquire-environment! when
   :workflow-id is present in env-config. Also callable directly.

   Arguments:
   - workflow-id    Workflow identifier (used as registry key and scratch-ref suffix)
   - worktree-path  Absolute path to the scratch worktree"
  worktree-registry/register-worktree-entry!)

(def ^{:stratum 0} release-worktree-entry!
  "Mark a registry entry as :released while preserving the scratch ref.

   Called automatically by the WorktreeExecutor's release-environment!.
   Also callable directly when lifecycle management is handled outside the
   executor (e.g. Fleet or K8s teardown paths).

   The underlying git scratch ref is NOT deleted here — use gc-scratch-refs!."
  worktree-registry/release-worktree-entry!)

(def ^{:stratum 0} derive-parent-repo-path
  "Derive the parent repository path from a linked worktree path.

   Uses `git rev-parse --git-common-dir` to locate the shared .git directory,
   then returns the directory that contains it (the parent repo root).

   Returns result/ok {:parent-repo-path string} or result/err."
  worktree-impl/derive-parent-repo-path)

(def ^{:stratum 0} notify-file-written!
  "Snapshot a file written inside a worktree into the workflow's scratch ref.

   Called by the layer that processes Write tool responses from agents running
   inside the worktree. Derives the parent repo path via git plumbing and
   delegates to scratch-commit! without touching the worktree's index or
   working tree.

   Arguments:
   - worktree-path  Absolute path to the scratch worktree
   - workflow-id    Workflow identifier (used as scratch-ref suffix)
   - phase          Current phase label (e.g. \"implement\", \"verify\")
   - file-path      Absolute path to the file that was written

   Returns result/ok with scratch-commit data or result/err."
  worktree-impl/notify-file-written!)

;; Scratch-ref GC queue — deferred, daemon-free garbage collection
(def ^{:stratum 0} gc-queue-path
  "Return the absolute path string for `~/.miniforge/scratch-gc-queue.edn`.
   Creates `~/.miniforge/` when it does not exist."
  scratch-gc-queue/gc-queue-path)

(def ^{:stratum 0} gc-default-max-age-days
  "Default scratch-ref retention period in days (7).  Reference this from CLI
   commands instead of duplicating the magic number."
  scratch-gc-queue/default-max-age-days)

(def ^{:stratum 0} enqueue-workflow-gc!
  "Append a GC entry for `workflow-id` to `~/.miniforge/scratch-gc-queue.edn`.

   Called at workflow completion (success or failure) so the corresponding
   scratch ref becomes eligible for GC after 7 days.

   Returns result/ok `{:workflow-id str :queue-size int}` or result/err."
  scratch-gc-queue/enqueue-workflow-gc!)

(def ^{:stratum 0} run-deferred-gc!
  "Scan the GC queue and delete stale scratch refs if any entries are overdue.

   Pass `parent-repo-path` (the git repo whose `refs/miniforge/scratch/` to clean)
   and optionally `max-age-days` (default 7).

   Returns result/ok `{:pruned int :remaining int :gc-result map-or-nil}` or
   result/err."
  scratch-gc-queue/run-deferred-gc!)

;------------------------------------------------------------------------------ Layer 1

;; Convenience functions
(defn ^{:stratum 1} create-dag-from-tasks
  "Create a complete DAG run state from a sequence of task definitions.

   Arguments:
   - dag-id: UUID for the DAG
   - task-defs: Sequence of maps with :task/id and :task/deps

   Options:
   - :budget - Budget constraints
   - :state-profile - Task lifecycle profile keyword or map
   - :state-profile-provider - Provider map for keyword profile lookup
   - :max-fix-iterations - Default max fix iterations
   - :max-ci-retries - Default max CI retries

   Example:
     (create-dag-from-tasks
       (random-uuid)
       [{:task/id a-id :task/deps #{}}
        {:task/id b-id :task/deps #{a-id}}
        {:task/id c-id :task/deps #{a-id}}]
       :budget {:max-tokens 500000})"
  [dag-id task-defs & {:keys [budget state-profile state-profile-provider
                              max-fix-iterations max-ci-retries]
                       :or {max-fix-iterations 5 max-ci-retries 3}}]
  (let [tasks (->> task-defs
                   (map (fn [def]
                          [(:task/id def)
                           (create-task-state
                            (:task/id def)
                            (or (:task/deps def) #{})
                            :state-profile state-profile
                            :state-profile-provider state-profile-provider
                            :max-fix-iterations max-fix-iterations
                            :max-ci-retries max-ci-retries)]))
                   (into {}))]
    (create-run-state dag-id tasks
                      :budget budget
                      :state-profile state-profile
                      :state-profile-provider state-profile-provider)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-dag
  "Execute a DAG to completion.
   Convenience wrapper around create-run-atom and run-scheduler.

   Arguments:
   - dag-id: UUID for the DAG
   - task-defs: Sequence of task definitions
   - context-opts: Options for create-scheduler-context
   - run-opts: Options for run-scheduler

   Returns final run state.

   Example:
     (execute-dag
       (random-uuid)
       [{:task/id a-id :task/deps #{}}
        {:task/id b-id :task/deps #{a-id}}]
       {:logger my-logger :execute-task-fn my-executor}
       {:poll-interval-ms 500})"
  [dag-id task-defs context-opts run-opts]
  (let [run-state (create-dag-from-tasks dag-id task-defs
                                         :budget (:budget context-opts))
        run-atom (create-run-atom run-state)
        context (apply create-scheduler-context (mapcat identity context-opts))]
    (apply run-scheduler run-atom context (mapcat identity run-opts))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Quick example: Create and run a simple DAG
  (def a-id (random-uuid))
  (def b-id (random-uuid))
  (def c-id (random-uuid))

  ;; Create DAG: a -> b, a -> c (b and c can run in parallel after a)
  (def run-state
    (create-dag-from-tasks
     (random-uuid)
     [{:task/id a-id :task/deps #{}}
      {:task/id b-id :task/deps #{a-id}}
      {:task/id c-id :task/deps #{a-id}}]
     :budget {:max-tokens 100000}))

  ;; Check initial ready tasks
  (ready-tasks run-state)  ; => #{a-id}

  ;; Create run atom for mutable operations
  (def run-atom (create-run-atom run-state))

  ;; Transition task a through states
  (transition-task! run-atom a-id :ready nil)
  (transition-task! run-atom a-id :implementing nil)

  ;; Simulate completion
  (mark-merged! run-atom a-id nil)

  ;; Now b and c should be ready
  (ready-tasks @run-atom)  ; => #{b-id c-id}

  ;; Full execution would use:
  ;; (execute-dag dag-id task-defs
  ;;              {:logger logger :execute-task-fn my-impl}
  ;;              {:poll-interval-ms 1000})

  ;; Executor usage:
  ;; (def executors (create-executor-registry
  ;;                 {:docker {:image "miniforge/runner:latest"}}))
  ;; (def exec (select-executor executors))
  ;; (with-environment exec task-id {:branch "main"}
  ;;   (fn [env] (executor-execute! exec (:environment-id env) "make test" {})))

  :leave-this-here)
