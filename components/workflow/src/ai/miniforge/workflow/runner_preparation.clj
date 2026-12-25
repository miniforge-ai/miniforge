;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.workflow.runner-preparation
  "Construct pipelines and execution contexts without an upward runner dependency."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.dag-executor.interface :as dag-exec]
            [ai.miniforge.llm.interface :as llm-impl]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [ai.miniforge.tenancy.interface :as tenancy]
            [ai.miniforge.workflow.context :as ctx]
            [ai.miniforge.workflow.default-branch :as default-branch]
            [ai.miniforge.workflow.fsm :as workflow-fsm]
            [ai.miniforge.workflow.host-restore :as host-restore]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-defaults :as defaults]
            [ai.miniforge.workflow.runner-environment :as env]
            [slingshot.slingshot :refer [try+]]))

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
   First refuses a run that is not governed when the user config requires
   governed execution, and a governed run whose LLM client gives the Codex
   agent network access, whether or not its environment was pre-acquired.
   With `:skip-environment?` set, a local run acquires nothing and runs
   with no worktree, for a workflow whose phases only read and write data;
   one that also needs an environment is refused
   (`refuse-skipped-environment-conflict!`). A governed capsule acquired
   before the run is warned about for its egress here
   (`env/warn-pre-acquired-egress!`), since its acquisition did not.
   A resume starts from its workspace's branch (:resume), which
   acquisition uses before any other. Else the run starts from the branch
   OPTS or INPUT names. Else a local run starts from the host
   repository's default (`default-branch/resolve-default`), whose refs
   its worktree is cut from, and a governed run acquires with no branch,
   so its capsule clones the remote's default, and starts from the branch
   the clone reports as its :base-branch (:remote-default). A capsule
   that cloned nothing, with no repo-url, reports none, and the run takes
   the host's default. The opts returned record which as :branch-source.
   That last lookup runs after acquisition and before the runner installs
   its cleanup, so a lookup that throws, as on an interrupt, releases the
   environment and its host worktree first (`env/release-acquired!`)."
  [workflow input opts]
  (env/refuse-local-when-governed-required! (:workflow/id workflow) (:execution-mode opts)
                                            (:executor opts))
  (env/refuse-network-access-when-governed! (:workflow/id workflow) (:execution-mode opts)
                                            (llm-impl/client-network-access? (:llm-backend opts)))
  (env/refuse-skipped-environment-conflict! (:workflow/id workflow) opts)
  (if (or (:skip-environment? opts) (and (:executor opts) (:environment-id opts)))
    (do (when (and (:executor opts) (:environment-id opts))
          (env/warn-pre-acquired-egress! opts))
        [nil opts])
    (let [repo-url (get opts :repo-url (get input :repo-url))
          repo-path (get opts :repo-path (get input :repo-path "."))
          resumed  (get-in opts [:resume-workspace :branch])
          named    (get opts :branch (get input :branch))
          governed? (= :governed (:execution-mode opts))
          ;; No branch named: the repository's default, not "main". A
          ;; governed run's is known once its capsule has cloned.
          given    (cond
                     resumed   {:branch resumed :source :resume}
                     named     {:branch named :source :named}
                     governed? nil
                     :else     (default-branch/resolve-default repo-path :local))
          acquired (env/acquire-execution-environment!
                    (:workflow/id workflow)
                    {:repo-url        repo-url
                     :branch          (:branch given)
                     :repo-path       repo-path
                     :execution-mode  (:execution-mode opts)
                     :executor-config (:executor-config opts)
                     :runtime-config  (:runtime-config opts)
                     :resume-workspace (:resume-workspace opts)
                     :event-stream    (:event-stream opts)
                     :run-id          (:workflow-id opts)})
          cloned   (get-in acquired [:environment-metadata :base-branch])
          resolved (cond
                     (or given (not governed?)) given
                     cloned  {:branch cloned :source :remote-default}
                     :else   (try+ (default-branch/resolve-default repo-path :governed)
                               (catch Object _
                                 (cleanup/after-failure! (:throwable &throw-context)
                                                         (partial env/release-acquired! acquired)))))
          branch   (:branch resolved)
          _ (env/require-start! (:expected-start-commit opts) branch acquired)]
      [acquired (if acquired
                  (merge opts {:branch branch :branch-source (:source resolved)} acquired)
                  opts)])))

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

(defn- ^{:stratum 0} with-governed-client
  "`opts` with a governed run's LLM client marked governed
   (`llm/governed-client`), so no call through it starts the agent CLI as
   a host process (N11 §6.1). The run's agents, judges and curator take
   their client from the context built from these opts, or derive it from
   that one with the mark kept. A local run's opts are returned unchanged."
  [opts]
  (cond-> opts
    (and (= :governed (get opts :execution-mode)) (some? (get opts :llm-backend)))
    (update :llm-backend llm-impl/governed-client)))

(defn- ^{:stratum 0} governed-capsule? [opts]
  (boolean (and (= :governed (:execution-mode opts))
                (:executor opts) (:environment-id opts))))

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

(defn- ^{:stratum 1} governed-capsule-missing-anomaly
  "Return an `:invalid-input` anomaly when `:governed` mode is requested
   without a pre-acquired capsule executor + environment-id, otherwise nil.

   Governed mode forbids worktree fallback (N11 §7.4); the runner refuses
   to silently downgrade. Check before assembling the execution context."
  [opts]
  (let [mode (get opts :execution-mode :local)]
    (when (and (= :governed mode) (not (governed-capsule? opts)))
      (anomaly/anomaly :invalid-input
                       (messages/t :governed/no-capsule)
                       {:execution-mode :governed
                        :has-executor? (some? (get opts :executor))
                        :has-environment-id? (some? (get opts :environment-id))}))))

(defn- ^{:stratum 1} assemble-initial-context
  "Construct the initial execution context map. Caller is responsible for
   running [[governed-capsule-missing-anomaly]] first; reaching this function
   with `:governed` mode but no capsule is a programmer error."
  [workflow input opts run-pipeline]
  (let [resume-machine-snapshot (:resume-machine-snapshot opts)
        resume-phase-results (:resume-phase-results opts)
        mode      (get opts :execution-mode :local)
        governed? (governed-capsule? opts)
        capsule-exec-fn (when governed?
                          (llm-impl/capsule-exec-fn
                           {:execute! dag-exec/execute!
                            :copy-to! dag-exec/copy-to!
                            :executor (get opts :executor)
                            :env-id   (get opts :environment-id)
                            ;; The capsule's own checkout: the host worktree path
                            ;; a runner-acquired capsule records does not exist in it.
                            :workdir  (or (get opts :capsule-workdir)
                                          (get opts :worktree-path)
                                          (defaults/default-workdir))}))
        base-context (if (and resume-machine-snapshot resume-phase-results)
                       (ctx/restore-context workflow input
                                            resume-machine-snapshot
                                            resume-phase-results
                                            opts)
                       (ctx/create-context workflow input opts))
        environment-metadata (or (get opts :environment-metadata)
                                 (:execution/environment-metadata base-context))]
    (-> base-context
        (assoc :execution/executor (get opts :executor)
               :execution/environment-id (get opts :environment-id)
               :execution/worktree-path (get opts :worktree-path
                                             (get opts :sandbox-workdir))
               :execution/mode mode
               :execution/capsule-workdir (get opts :capsule-workdir)
               :execution/started-at (java.time.Instant/now)
               :execution/environment-metadata environment-metadata
               :execution/execute-fn (when governed? dag-exec/execute!)
               :execution/exec-fn capsule-exec-fn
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
   context carries its LLM client marked governed (`with-governed-client`).

   The supplied run-pipeline port is stored unchanged for nested execution;
   context preparation has no dependency on the runner namespace."
  [workflow input opts run-pipeline]
  (or (host-restore/refusal workflow input opts :context)
      (governed-capsule-missing-anomaly opts)
      (unowned-run-anomaly opts)
      (assemble-initial-context workflow input (with-governed-client opts) run-pipeline)))

(comment ::runner-preparation)
