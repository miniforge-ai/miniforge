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
(ns ai.miniforge.cli.workflow-runner
  (:require
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.supervisory-state.interface :as supervisory]
   [ai.miniforge.automation-edge-correlator.interface :as correlator]
   [ai.miniforge.workflow.interface.resume :as workflow-resume]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.runtime-env :as runtime-env]
   [ai.miniforge.cli.workflow-runner.chain :as chain]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.execution :as execution]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.max-time :as max-time]
   [ai.miniforge.cli.workflow-runner.lifecycle :as lifecycle]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.control :as control]
   [ai.miniforge.cli.workflow-runner.paths :as paths]
   [ai.miniforge.cli.workflow-runner.preflight :as preflight]
   [ai.miniforge.cli.workflow-runner.listing :as listing]
   [ai.miniforge.cli.workflow-runner.provenance :as provenance]
   [ai.miniforge.cli.workflow-runner.setup :as setup]
   [ai.miniforge.cli.workflow-runner.spec-kanban :as spec-kanban]
   [ai.miniforge.cli.workflow-runner.sandbox :as sandbox]
   [ai.miniforge.cli.workflow-runner.sandbox-clone-target :as clone-target]
   [ai.miniforge.cli.workflow-runner.dashboard :as dashboard]
   [ai.miniforge.workflow.interface :as workflow]
   [slingshot.slingshot :refer [try+ throw+]]
   [ai.miniforge.dag-executor.interface :as gc-queue]
   [ai.miniforge.cli.worktree :as worktree]
   [ai.miniforge.cli.workflow-runner.gc-hooks :as gc-hooks]
   [ai.miniforge.llm.interface :as llm]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} thrown-spec-filer
  "An `:on-run-thrown` callback, which run-pipeline calls while the run still
   holds its owner lock: files the spec of a run that threw a classified
   failure under work/failed/ and points the run's manifest there, and
   records in OUTCOME that the run threw as its owner, so the runner's catch
   leaves the spec alone. A throw with no class (an interruption) is a
   cancellation, and its spec stays."
  [provenance outcome]
  (fn [run-id root thrown throwable]
    (reset! outcome {:run/threw-as-owner? true})
    (when (execution/thrown-failure-class thrown throwable)
      (spec-kanban/finish-spec-on-throw! provenance {:run-id (str run-id) :checkpoint-root root}))))

(defn- ^{:stratum 0} result-recorder
  "RUN-PIPELINE, recording in OUTCOME the result it returned, for a throw
   that comes after the run returned (publishing or printing the result)."
  [run-pipeline outcome]
  (fn [workflow input opts]
    (let [result (run-pipeline workflow input opts)]
      (reset! outcome {:run/result result})
      result)))

(defn- ^{:stratum 0} cycle-runs?
  "Whether the meta-loop cycle runs after a run that ended as OUTCOME (see
   `settle-spec!`): not after a cancel (a returned cancelled result, or an
   interrupt, whose failed event names no class). N3: consumers that count
   failures do not count it; its entries wait for the next run's cycle."
  [{:run/keys [result thrown throwable]}]
  (if result
    (not= :cancelled (workflow/run-outcome result))
    (some? (execution/thrown-failure-class thrown throwable))))

(defn- ^{:stratum 0} settle-spec!
  "Settle a run's work spec from OUTCOME, how the run ended: the result it
   returned (`:run/result`), or what it threw (`:run/thrown`, carried by
   `:run/throwable`) and whether it threw as its owner
   (`:run/threw-as-owner?`). A returned run's spec is finished from its
   result, also when publishing or printing it threw afterwards. An
   interrupted run's spec stays; one that threw as its owner was filed under
   the owner lock (`thrown-spec-filer`); the lock's busy refusal leaves it to
   the live run. A run that threw before taking the lock has no manifest of
   its own, so only the file moves."
  [provenance {:run/keys [result thrown throwable threw-as-owner?]}]
  (cond
    result (spec-kanban/finish-spec! provenance result)
    (or threw-as-owner?
        (workflow/run-owner-busy? thrown)
        (not (execution/thrown-failure-class thrown throwable))) nil
    :else (spec-kanban/finish-spec-on-throw! provenance nil)))

(defn- ^{:stratum 0} trigger-meta-loop-after-workflow!
  "Run a meta-loop cycle over the metrics the run's events fed through the
   subscription `run-workflow-from-spec!` attaches, and wait up to
   `control/meta-loop-cycle-wait-ms` for it. Failures are swallowed — the
   meta-loop must never crash the workflow runner; a wait that cannot be read starts none."
  []
  (try
    (let [wait-ms (control/meta-loop-cycle-wait-ms)]
      (deref (future (agent/run-cycle-from-context! (control/meta-loop-context!))) wait-ms nil))
    (catch InterruptedException _interrupted
      (.interrupt (Thread/currentThread)))
    (catch Exception _failed nil)))

(defn- ^{:stratum 0} record-verified-probe!
  "Only a completed provider round trip supplies a stamp. A skipped
   preflight supplies nil. Telemetry cannot change the run outcome."
  [stamp started-at]
  (when-let [vendor (get {:claude :anthropic :codex :openai} (:backend stamp))]
    (try+
      (agent/record-probe! (control/meta-loop-context!) vendor started-at)
      (catch InterruptedException _ (.interrupt (Thread/currentThread)))
      (catch map? _ nil)
      (catch Exception _ nil))))

(defn- ^{:stratum 0} attach-meta-loop-feed!
  "Feed this run's events on EVENT-STREAM to the meta loop's SLI metrics
   under SUBSCRIBER-ID. Failures are swallowed — the meta-loop must never
   crash the workflow runner."
  [event-stream subscriber-id]
  (try
    (agent/attach-run-stream! (control/meta-loop-context!) event-stream subscriber-id)
    (catch Exception _e nil)))

;; Workflow interface resolution and pipeline helpers
(defn- ^{:stratum 0} enqueue-workflow-gc-best-effort!
  "Append `workflow-id` to the scratch-ref GC queue.
   Never throws — GC housekeeping must not interfere with the workflow result."
  [workflow-id]
  (gc-hooks/enqueue-workflow-gc-best-effort! gc-queue/enqueue-workflow-gc! workflow-id))

(defn- ^{:stratum 0} run-gc-pass-best-effort!
  "Run the deferred scratch-ref GC pass piggybacked on workflow start.
   Never throws."
  []
  (gc-hooks/run-gc-pass-best-effort! worktree/worktree-root gc-queue/run-deferred-gc!))

(defn- ^{:stratum 0} assert-runtime-alignment!
  [spec context]
  (paths/assert-valid-source-root! context)
  (paths/assert-execution-worktree! context)
  (paths/assert-source-dir-alignment! spec context))

;; Relocated public vars re-exported so existing `:require [... :as
;; workflow-runner]` call sites (cli main, commands) resolve unchanged —
;; same convention as the dag-orchestrator split (miniforge#1485).
(def ^{:stratum 0} run-chain! chain/run-chain!)

(def ^{:stratum 0} list-chains! listing/list-chains!)

(def ^{:stratum 0} list-workflows! listing/list-workflows!)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-workflow!
  "Run workflow `workflow-id` and print its result in the `:output`
   format. With `:output :json`, stdout carries exactly one JSON
   document, the result or an error object: text printed on this thread
   (the header, warnings) goes to stderr, and live progress, which is
   printed from whichever thread publishes an event, is off. The result
   is printed once the run's cleanup has finished, so a cleanup failure
   yields the error document instead of a second one."
  [workflow-id {:keys [version output quiet event-stream dashboard-url]
                :or {version "latest" output :pretty quiet false}
                :as opts}]
  ;; Piggyback deferred GC on each workflow start — deletes scratch refs
  ;; from finished workflows that are older than the 7-day retention window.
  (run-gc-pass-best-effort!)
  (let [json? (= output :json)
        stdout *out*]
    (binding [*out* (if json? *err* *out*)]
      (try
        (let [;; Named workflows always run in a host worktree; refused
              ;; when the config requires governed execution.
              _ (execution-mode/allowed-mode! {:execution-mode :local})
              {:keys [load-workflow run-pipeline]} (setup/resolve-workflow-interface)
              ;; Create an event stream if none is provided. A --dashboard-url
              ;; run keeps it too: gates record each phase decision on it, and
              ;; without one every gated phase fails closed.
              stream (or event-stream
                         (try
                           (es/create-event-stream)
                           (catch Exception _ nil)))]
          (display/print-workflow-header workflow-id version quiet)
          (let [workflow-input (context/resolve-input opts)
                workflow (setup/load-and-validate-workflow load-workflow workflow-id version)
                artifact-store (execution/create-artifact-store quiet)
                callbacks (setup/create-phase-callbacks quiet)
                ;; Pass dashboard-url in callbacks if provided
                callbacks-with-url (cond-> callbacks
                                     dashboard-url (assoc :dashboard-url dashboard-url))
                progress-cleanup (display/start-progress! stream (or quiet json?))
                ;; BD-2b sub-3a: per-workflow manifest. Stamps an :active /
                ;; :live manifest before the pipeline starts and keeps the
                ;; owner lease renewed via a heartbeat while alive. The
                ;; happy path below marks :completed/:failed after drain;
                ;; the finally falls back to :cancelled if neither fired.
                manifest-handle (lifecycle/start-workflow-manifest! workflow-id stream)
                [result final]
                (try
                  (let [result (execution/execute-workflow-pipeline run-pipeline workflow workflow-input callbacks-with-url artifact-store stream)]
                    (lifecycle/mark-manifest-terminal! manifest-handle (workflow/run-outcome result))
                    ;; BD-2a shutdown ordering: fence late publishers for this
                    ;; workflow, then drain sinks before returning. quiesce!
                    ;; rejects any post-terminal `publish!` for this workflow
                    ;; (heartbeat / cleanup background threads); drain! waits
                    ;; for in-flight publishes to settle and asks each sink to
                    ;; flush. Without this, headless exits could land before the
                    ;; producer-side completion event was durable.
                    (let [shutdown (lifecycle/event-stream-shutdown! stream workflow-id opts)]
                      ;; BD-2b sub-3b: archive happens after drain so any
                      ;; events that landed between mark-terminal and drain
                      ;; are inside live/{wid}/ before the rename. Best-effort
                      ;; — failures are logged but don't propagate; the
                      ;; boot-time recovery pass picks up half-finished
                      ;; archives on next start.
                      (lifecycle/archive-workflow-manifest! manifest-handle workflow-id)
                      [result (cond-> result
                                (some? shutdown) (assoc :event-durability shutdown))]))
                  (finally
                    ;; Every exit path — completion or pipeline throw — must
                    ;; release the transit store opened above; the old
                    ;; success-branch-only close leaked it on the throw path.
                    ;; close-artifact-store is nil-safe and swallows close-time
                    ;; exceptions, so one unconditional call covers all exits.
                    ;; First in the finally: the manifest and progress cleanups
                    ;; below do IO and may themselves throw, which would skip
                    ;; any close placed after them.
                    (execution/close-artifact-store artifact-store)
                    ;; If we got here without marking, the pipeline threw or was
                    ;; otherwise aborted before the success branch ran. Classify
                    ;; as :cancelled to mirror the existing event-stream
                    ;; publish-failure-event! :cancelled branch.
                    (lifecycle/mark-manifest-terminal! manifest-handle :cancelled)
                    (lifecycle/finish-workflow-manifest! manifest-handle)
                    (progress-cleanup)
                    ;; Schedule deferred GC for this workflow's scratch ref — fires
                    ;; here (finally) so it runs on both normal completion and any
                    ;; exception path.  The ref will be deleted on a future
                    ;; run-gc-pass-best-effort! call once older than 7 days.
                    (enqueue-workflow-gc-best-effort! workflow-id)))]
            (binding [*out* stdout]
              (display/print-result result opts))
            final))
        (catch Exception e
          (if json?
            (binding [*out* stdout]
              (display/print-result {:status "error"
                                     :error (or (:anomaly/message (ex-data e)) (ex-message e))
                                     :data (ex-data e)}
                                    opts))
            (when-not quiet
              (println (display/colorize :red (messages/t :workflow-runner/run-error
                                                          {:error (or (:anomaly/message (ex-data e))
                                                                      (ex-message e))})))))
          (throw e))))))

(defn ^{:stratum 1} run-workflow-from-spec! [spec {:keys [quiet] :or {quiet false} :as opts}]
  ;; Piggyback deferred GC on each spec-driven workflow start.
  (run-gc-pass-best-effort!)
  (try+
    (let [;; Explicit --execution-mode, else the config's; refused before
          ;; any setup when the config requires governed execution.
          mode (execution-mode/allowed-mode! opts)
          ;; --max-time in seconds, refused for a run without a limit.
          max-time-seconds (max-time/max-time-seconds opts mode (workflow/longest-limit-seconds))
          {:keys [load-workflow run-pipeline]} (setup/resolve-workflow-interface)
          ;; Create initial LLM client for workflow selection
          backend-override (:backend opts)
          ;; Counts every LLM call of the run, helper calls too, for the summary.
          usage-ledger (llm/create-usage-ledger)
          selection-llm-client (context/client-for-mode
                                mode (context/create-llm-client nil spec quiet backend-override
                                                                usage-ledger))
          _ (context/refuse-network-access-when-governed! mode selection-llm-client)
          workflow-type (setup/select-workflow-type spec selection-llm-client quiet)
          workflow-version (get spec :spec/workflow-version "latest")
          workflow (setup/load-or-create-workflow load-workflow workflow-type workflow-version)
          enriched-spec (context/decorate-spec-with-runtime-context spec opts)
          ;; Infer repo URL and branch for execution environment (Docker clone / worktree).
          ;; Reuses sandbox helpers which fall back to `git remote get-url origin`.
          repo-url (sandbox/infer-repo-url spec enriched-spec)
          sandbox? (or (:sandbox opts) (:spec/sandbox spec))
          _ (when (or sandbox? (= :governed mode))
              (clone-target/refuse-missing-repo-url! spec repo-url))
          ;; In governed mode, always clone main — the capsule creates a fresh
          ;; working copy, not a checkout of the host worktree's branch.
          branch   (if (= :governed mode)
                     (or (:spec/branch spec) "main")
                     (sandbox/infer-branch spec enriched-spec))
          workflow-input (context/spec->workflow-input enriched-spec)
          artifact-store (execution/create-artifact-store quiet)
          event-stream (es/create-event-stream)
          _supervisor (supervisory/attach! event-stream)
          ;; N15-6: see meta-loop attach above for rationale.
          _correlator (correlator/attach! event-stream)
          workflow-id (setup/governed-workflow-id
                       (get-in enriched-spec [:spec/metadata :session-id]) quiet)
          ;; Control state the governed operator channel flips for
          ;; :pause / :resume / :cancel interventions.
          control-state (es/create-control-state)
          ;; The meta loop's subscription to this run's events, which feed
          ;; its SLI metrics. Removed in the finally below.
          sli-subscriber [::sli-feed workflow-id]
          ;; Create workflow-specific LLM client for execution
          llm-client (context/client-for-mode
                      mode (context/create-llm-client workflow spec quiet backend-override
                                                      usage-ledger))
          _ (context/refuse-network-access-when-governed! mode llm-client)
          callbacks (setup/create-phase-callbacks quiet)
          base-context (let [ctx (context/create-workflow-context
                                  {:callbacks callbacks
                                   :artifact-store artifact-store
                                   :event-stream event-stream
                                   :workflow-id workflow-id
                                   :workflow-type workflow-type
                                   :workflow-version workflow-version
                                   :llm-client llm-client
                                   :quiet quiet
                                   :spec-title (:spec/title spec)
                                   :control-state control-state
                                   :skip-lifecycle-events true
                                   :execution-opts (:execution-opts opts)
                                   :source-dir (:spec/source-dir spec)})]
                        ;; Assoc repo-url, branch, and (optionally) execution-mode
                        ;; so runner.clj can clone into a container or create a
                        ;; worktree. runtime-config carries MINIFORGE_RUNTIME to
                        ;; the governed capsule's runtime selection. repo-path is
                        ;; the spec's repository (:source-root): without it the
                        ;; runner cuts the task worktree from the process's
                        ;; working directory, which can be another repository.
                        ;; --worktree does not override it: that path is where
                        ;; the backend preflight runs, and where the run works
                        ;; only when no task worktree can be acquired.
                        ;; A governed run's time limit is set here, before
                        ;; `setup-sandbox-context` can acquire its capsule,
                        ;; so that capsule stops at the limit too (N11 §2.2).
                        ;; :max-time-seconds stays in the context, so the
                        ;; runner's own computation of the limit keeps it.
                         (workflow/with-run-time-limit
                           workflow
                           (cond-> (assoc ctx
                                          :repo-url repo-url
                                          :branch branch
                                          :repo-path (:source-root ctx)
                                          :execution-mode mode
                                          :runtime-config (runtime-env/selection-config))
                             max-time-seconds (assoc :max-time-seconds max-time-seconds))))
          [context sandbox-cleanup] (sandbox/setup-sandbox-context base-context sandbox? spec enriched-spec quiet)
          progress-cleanup (display/start-progress! event-stream quiet)]
      (try
        ;; Acquire the governed control path first inside the try, after
        ;; every binding that may throw, so the finally below always runs
        ;; its cleanups even if registration fails. The consumer is
        ;; process-scoped; this workflow only registers its live handles.
        (control/register-workflow-control! workflow-id control-state event-stream)
        (attach-meta-loop-feed! event-stream sli-subscriber)
        (when-not quiet
          ;; The registered id, so the operator can pass it to `workflow cancel`.
          (display/print-workflow-header (str workflow-id) "adhoc" quiet))
        (dashboard/print-dashboard-status! quiet)
        (assert-runtime-alignment! spec context)
        (provenance/print-runtime-provenance! quiet context)
        (let [started-at (java.util.Date.)
              stamp (preflight/run-backend-preflight! quiet llm-client context)]
          (record-verified-probe! stamp started-at))
        (let [[provenance run-input] (spec-kanban/start-spec! workflow-input
                                                              (:spec/provenance enriched-spec))
              ;; What the run recorded: that it threw as its owner (the
              ;; :on-run-thrown callback, called under the owner lock), or
              ;; the result it returned.
              outcome (atom nil)
              result (try+
                       (execution/execute-with-events {:run-pipeline (result-recorder run-pipeline outcome)
                                                       :workflow workflow
                                                       :workflow-input run-input
                                                       :context (assoc context :on-run-thrown
                                                                       (thrown-spec-filer provenance outcome))
                                                       :artifact-store artifact-store
                                                       :event-stream event-stream
                                                       :workflow-id workflow-id
                                                       :sandbox-cleanup sandbox-cleanup
                                                       :opts opts
                                                       :usage-ledger usage-ledger})
                       (catch Object thrown
                         ;; A failure settling the spec is warned about, and
                         ;; the run's own exception is still rethrown.
                         (let [ended (assoc @outcome :run/thrown thrown
                                            :run/throwable (:throwable &throw-context))]
                           (spec-kanban/try-filing! (partial settle-spec! provenance ended))
                           (when (cycle-runs? ended)
                             (trigger-meta-loop-after-workflow!)))
                         (throw+)))]
          (settle-spec! provenance {:run/result result})
          (when (cycle-runs? {:run/result result})
            (trigger-meta-loop-after-workflow!))
          result)
        (finally
          (progress-cleanup)
          (es/unsubscribe! event-stream sli-subscriber)
          (control/release-workflow-control! workflow-id)
          ;; Schedule deferred GC for this workflow's scratch ref — in finally
          ;; so it fires on both normal completion and exception exit paths.
          (enqueue-workflow-gc-best-effort! workflow-id))))
    (catch Object _
      (let [e (:throwable &throw-context)]
        (when-not quiet
          (println (display/colorize :red (messages/t :workflow-runner/spec-execution-failed
                                                      {:error (or (:anomaly/message (ex-data e))
                                                                  (ex-message e))})))
          (flush))
        (throw+)))))

;------------------------------------------------------------------------------ Layer 2

;; Resume workflow from checkpointed DAG state
(defn ^{:stratum 2} resume-workflow-from-spec!
  "Resume a previously failed or paused workflow from checkpointed DAG state.

   Arguments:
   - workflow-id: UUID string of the workflow to resume
   - spec: The original spec map (same spec file used for the initial run)
   - opts: Same opts as run-workflow-from-spec!"
  [workflow-id-str spec {:keys [quiet] :or {quiet false} :as opts}]
  (let [resume-ctx (try
                     (workflow-resume/resume-context workflow-id-str)
                     (catch Exception e
                       (when-not quiet
                         (println (display/colorize :red
                                                    (messages/t :workflow-runner/resume-state-failed {:error (ex-message e)}))))
                       nil))]
    (when-not quiet
      (println (display/colorize :cyan
                                 (messages/t :workflow-runner/resuming {:workflow-id workflow-id-str})))
      (println (display/colorize :cyan
                                 (messages/t :workflow-runner/previously-completed {:count (count (:pre-completed-ids resume-ctx))})))
      (when (seq (:pre-completed-artifacts resume-ctx))
        (println (display/colorize :cyan
                                   (messages/t :workflow-runner/recovered-artifacts {:count (count (:pre-completed-artifacts resume-ctx))})))))
    (if (and resume-ctx (seq (:pre-completed-ids resume-ctx)))
      ;; Re-run with pre-completed task IDs injected
      (let [execution-opts (-> (get opts :execution-opts {})
                               (assoc :pre-completed-dag-tasks
                                      (:pre-completed-ids resume-ctx))
                               (assoc :pre-completed-artifacts
                                      (:pre-completed-artifacts resume-ctx))
                               (assoc :pre-completed-dag-branches
                                      (:pre-completed-branches resume-ctx)))
            opts-with-resume (assoc opts :execution-opts execution-opts)]
        (run-workflow-from-spec! spec opts-with-resume))
      (do
        (when-not quiet
          (println (display/colorize :yellow
                                     (messages/t :workflow-runner/no-completed-tasks))))
        (run-workflow-from-spec! spec opts)))))
