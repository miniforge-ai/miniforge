;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.workflow.runner-preparation
  "Construct pipelines and execution contexts without an upward runner dependency."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.clock.interface :as clock]
            [ai.miniforge.dag-executor.interface :as dag-exec]
            [ai.miniforge.llm.interface :as llm-impl]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.tenancy.interface :as tenancy]
            [ai.miniforge.workflow.context :as ctx]
            [ai.miniforge.workflow.fsm :as workflow-fsm]
            [ai.miniforge.workflow.host-restore :as host-restore]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-defaults :as defaults]
            [ai.miniforge.workflow.runner-environment :as env]
            [ai.miniforge.workflow.runner-outcome :as outcome]
            [ai.miniforge.workflow.runner-time-limit :as time-limit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} legacy-phase-interceptor
  [phase-def]
  (phase/get-phase-interceptor
   {:phase (:phase/id phase-def)
    :config phase-def}))

(defn ^{:stratum 0} validate-pipeline
  "Validate a workflow pipeline. Returns {:valid? bool :errors [] :warnings []}."
  [workflow]
  (let [phase-validation (phase/validate-pipeline workflow)
        machine-validation (workflow-fsm/validate-execution-machine workflow)]
    {:valid? (and (:valid? phase-validation)
                  (:valid? machine-validation))
     :errors (vec (concat (:errors phase-validation)
                          (:errors machine-validation)))
     :warnings (vec (concat (:warnings phase-validation)
                            (:warnings machine-validation)))}))

(defn ^{:stratum 0} acquire-environment
  "Acquire an isolated execution environment (worktree or Docker capsule).
   Returns [acquired-env opts'] where acquired-env is nil when pre-acquired.
   First refuses an `:executor` that is not a TaskExecutor, a run that is
   not governed when the user config requires governed execution, and a
   governed run whose LLM client gives the Codex
   agent network access, whether or not its environment was pre-acquired.
   With `:skip-environment?` set, a local run acquires nothing and runs
   with no worktree, for a workflow whose phases only read and write data;
   one that also needs an environment is refused
   (`refuse-skipped-environment-conflict!`). A governed capsule acquired
   before the run is warned about for its egress here
   (`env/warn-pre-acquired-egress!`), since its acquisition did not,
   unless the run has timed out by then and starts no phase.

   A governed run's opts' carry its :run-time-limit
   (`time-limit/with-run-time-limit`). That is the deadline opts already
   carry, a parent run's or the CLI's, when the run sets no limit of its
   own or its own ends later; else its own limit, from now. The 6-hour
   default is its own limit only when opts carry no deadline. The capsule
   it acquires is given the deadline, and its executor the time left at
   launch, so it stops itself by then (N11 §2.2). With
   none left, or when acquisition fails or returns after the deadline,
   opts' carry the run's timeout as :execution/timed-out-before-start
   (`outcome/call-before-deadline`): the run then fails with it and starts
   no phase. An environment acquired by then is still returned, and merged
   into opts', so the run releases it. A run that acquires nothing, with
   none left, carries the timeout the same way. A caller that acquired
   the capsule itself (a spec run with `:spec/sandbox`) passes its own
   timeout there, which is kept, with its cause, and nothing is
   acquired."
  [workflow input opts]
  (env/refuse-non-executor! (:workflow/id workflow) (:executor opts))
  (env/refuse-local-when-governed-required! (:workflow/id workflow) (:execution-mode opts)
                                            (:executor opts))
  (env/refuse-network-access-when-governed! (:workflow/id workflow) (:execution-mode opts)
                                            (llm-impl/client-network-access? (:llm-backend opts)))
  (env/refuse-skipped-environment-conflict! (:workflow/id workflow) opts)
  (if (or (:skip-environment? opts)
          (and (:executor opts) (:environment-id opts))
          (:execution/timed-out-before-start opts))
    (let [opts        (time-limit/with-run-time-limit workflow opts (clock/now-ms))
          [_ timeout] (outcome/call-before-deadline (get opts :run-time-limit) (constantly nil))]
      ;; A run timed out by then, by the caller or here, starts no phase.
      (when (and (:executor opts) (:environment-id opts)
                 (not (or timeout (:execution/timed-out-before-start opts))))
        (env/warn-pre-acquired-egress! opts))
      ;; A caller's own timeout, with its cause, is kept.
      [nil (cond-> opts timeout (update :execution/timed-out-before-start #(or % timeout)))])
    (let [opts     (time-limit/with-run-time-limit workflow opts (clock/now-ms))
          run-limit (get opts :run-time-limit)
          repo-url (get opts :repo-url (get input :repo-url))
          branch   (get opts :branch (get input :branch "main"))
          repo-path (get opts :repo-path (get input :repo-path "."))
          env-opts {:repo-url        repo-url
                    :branch          branch
                    :repo-path       repo-path
                    :execution-mode  (:execution-mode opts)
                    :executor-config (:executor-config opts)
                    :runtime-config  (:runtime-config opts)
                    :resume-workspace (:resume-workspace opts)
                    :merge-parents   (:workspace/merge-parents opts)
                    :host-base-branch (:host-base-branch opts)
                    :event-stream    (:event-stream opts)
                    :run-id          (:workflow-id opts)}
          [acquired timeout] (outcome/call-before-deadline
                              run-limit
                              #(env/acquire-execution-environment!
                                (:workflow/id workflow)
                                (assoc env-opts :deadline-ms (outcome/capsule-deadline-ms run-limit))))
          _ (when-not timeout (env/require-start! (:expected-start-commit opts) branch acquired))]
      [acquired (cond-> opts
                  acquired (merge {:branch branch} acquired)
                  timeout  (assoc :execution/timed-out-before-start timeout))])))

(defn ^{:stratum 0} admit-input
  "Caller input as a fresh run admits it, once: without the input keys a
   pipeline phase's lifecycle owns (its interceptor's :owned-input-keys).
   Only that lifecycle writes them, so a caller's value is never trusted. A
   resume is not admitted: it continues the checkpointed run's input whole,
   lifecycle-owned keys included."
  [pipeline input opts]
  (if (or (not (map? input)) (:resume-machine-snapshot opts) (:resume-phase-results opts))
    input
    (apply dissoc input (mapcat :owned-input-keys pipeline))))

(defn ^{:stratum 0} input-refusal
  "The anomaly the first pipeline phase to refuse a fresh run's admitted
   `input` gives through its interceptor's `:refuse-input`, or nil when
   none refuses. A phase refuses input it cannot work on, such as a review
   with no declared scope, so the run fails before earlier phases spend
   work the refusing phase would throw away. A resume is not checked: it continues
   a checkpointed run, and a refusal would be persisted over that run's
   checkpoint."
  [pipeline input opts]
  (when-not (or (:resume-machine-snapshot opts) (:resume-phase-results opts))
    (some (fn [{:keys [refuse-input]}] (when refuse-input (refuse-input input)))
          pipeline)))

(defn ^{:stratum 0} resumed-or-new-context
  "The context a run starts from: its checkpoint's, restored from the
   snapshot and phase results in OPTS, when both are given, else a new
   one. A resume keeps its saved artifacts and acting identity this way,
   whether it then runs or times out before it starts
   (`runner-session/initial-context`)."
  [workflow input opts]
  (if (and (:resume-machine-snapshot opts) (:resume-phase-results opts))
    (ctx/restore-context workflow input (:resume-machine-snapshot opts) (:resume-phase-results opts) opts)
    (ctx/create-context workflow input opts)))

(defn ^{:stratum 0} environment-context
  "The keys of a run's context that name its environment: OPTS' executor
   and environment id, and OPTS' environment metadata, else
   BASE-CONTEXT's, a resume's checkpoint's. A run that times out before
   it starts takes them too (`runner-session/initial-context`), so its
   evidence names the capsule acquired by then."
  [base-context opts]
  {:execution/executor             (get opts :executor)
   :execution/environment-id       (get opts :environment-id)
   :execution/environment-metadata (or (get opts :environment-metadata)
                                       (:execution/environment-metadata base-context))})

(defn- ^{:stratum 0} governed-capsule? [opts]
  (boolean (and (= :governed (:execution-mode opts))
                (:executor opts) (:environment-id opts))))

(defn- ^{:stratum 0} capsule
  "The task capsule of a governed run's `opts`, as `llm/capsule-client`
   takes it: the executor, environment and the executor's own functions.
   The workdir is the capsule's own checkout: the host worktree path a
   runner-acquired capsule records does not exist in it."
  [opts]
  {:executor  (get opts :executor)
   :env-id    (get opts :environment-id)
   :workdir   (or (get opts :capsule-workdir)
                  (get opts :worktree-path)
                  (defaults/default-workdir))
   :execute!  dag-exec/execute!
   :copy-to!  dag-exec/copy-to!
   :exec-argv dag-exec/exec-argv})

(defn- ^{:stratum 0} unowned-run-anomaly
  "With `:require-operator?` set, an anomaly when a fresh run has no valid
   `:acting` context; otherwise nil. A resume is not checked here: the
   runner would persist the refusal over the run's checkpoint, so the
   resume command refuses before it writes anything."
  [opts]
  (when (and (:require-operator? opts)
             (not (:resume-machine-snapshot opts)))
    (let [acting (tenancy/require-acting opts :acting)]
      (when (anomaly/anomaly? acting)
        (anomaly/anomaly :invalid-input
                         (messages/t :tenancy/operator-required)
                         {:tenancy/refusal acting})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-governed-client
  "`opts` with a governed run's LLM client set to run the agent CLI in the
   run's task capsule (`llm/capsule-client`), never as a host process
   (N11 §6.1, §6.2). The run's agents, judges and curator take their client
   from the context built from these opts, or derive it from that one,
   keeping both. A local run's opts are returned unchanged."
  [opts]
  (cond-> opts
    (and (governed-capsule? opts) (some? (get opts :llm-backend)))
    (update :llm-backend llm-impl/capsule-client (capsule opts))))

(defn- ^{:stratum 1} governed-capsule-missing-anomaly
  "Return an `:invalid-input` anomaly when `:governed` mode is requested
   without a pre-acquired capsule executor + environment-id, or with a
   host executor (`:worktree`, which a host-guarded wrapper reports too),
   whose `execute!` would run the agent CLI on this host; otherwise nil.

   Governed mode forbids worktree fallback (N11 §7.4); the runner refuses
   to silently downgrade. Check before assembling the execution context."
  [opts]
  (let [mode     (get opts :execution-mode :local)
        executor (get opts :executor)]
    (when (= :governed mode)
      (cond
        (not (governed-capsule? opts))
        (anomaly/anomaly :invalid-input
                         (messages/t :governed/no-capsule)
                         {:execution-mode :governed
                          :has-executor? (some? executor)
                          :has-environment-id? (some? (get opts :environment-id))})

        (= :worktree (dag-exec/executor-type executor))
        (anomaly/anomaly :invalid-input
                         (messages/t :governed/host-executor)
                         {:execution-mode :governed :executor-type :worktree})))))

(defn- ^{:stratum 1} assemble-initial-context
  "Construct the initial execution context map. Caller is responsible for
   running [[governed-capsule-missing-anomaly]] first; reaching this function
   with `:governed` mode but no capsule is a programmer error."
  [workflow input opts run-pipeline]
  (let [mode      (get opts :execution-mode :local)
        governed? (governed-capsule? opts)
        base-context (resumed-or-new-context workflow input opts)]
    (-> base-context
        (merge (environment-context base-context opts))
        (assoc :execution/worktree-path (get opts :worktree-path
                                             (get opts :sandbox-workdir))
               :execution/mode mode
               :execution/capsule-workdir (get opts :capsule-workdir)
               :execution/started-at (java.time.Instant/now)
               :execution/time-limit (get opts :run-time-limit)
               :execution/execute-fn (when governed? dag-exec/execute!)
               :execution/write-session-files-fn (when governed? dag-exec/write-session-files!)
               :execution/remove-session-files-fn (when governed? dag-exec/remove-session-files!)
               :execution/task-branch (when governed?
                                        (str (defaults/task-branch-prefix)
                                             (:environment-id opts)))
               :execution/run-pipeline-fn run-pipeline))))

(defn ^{:stratum 1} build-pipeline
  "Build interceptor pipeline from workflow config."
  [workflow]
  (let [pipeline-config (:workflow/pipeline workflow)]
    (if (seq pipeline-config)
      (mapv phase/get-phase-interceptor pipeline-config)
      (mapv legacy-phase-interceptor
            (:workflow/phases workflow)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} build-initial-context
  "Build the initial execution context from workflow, input, and opts.

   Returns an `:unauthorized` anomaly for controller-only or inconsistent history,
   the assembled execution context on success, or an
   `:invalid-input` anomaly when `:governed` mode is requested but no
   capsule executor + `:environment-id` were supplied in `opts` (governed
   mode forbids worktree fallback, N11 §7.4), or when `:require-operator?`
   is set and a fresh run has no valid acting context. A governed run's
   context carries its LLM client set to run in the capsule
   (`with-governed-client`), and the executor's session-file functions for
   the agents' read-only session files (`artifact-session`).

   The supplied run-pipeline port is stored unchanged for nested execution;
   context preparation has no dependency on the runner namespace."
  [workflow input opts run-pipeline]
  (or (host-restore/refusal workflow input opts :context)
      (governed-capsule-missing-anomaly opts)
      (unowned-run-anomaly opts)
      (assemble-initial-context workflow input (with-governed-client opts) run-pipeline)))

(comment ::runner-preparation)
