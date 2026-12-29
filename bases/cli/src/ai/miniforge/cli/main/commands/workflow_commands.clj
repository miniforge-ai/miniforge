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
(ns ai.miniforge.cli.main.commands.workflow-commands
  "Workflow subcommands: execute (spec file), inspect, status, cancel,
   gc-scratch.

   Distinct from 'workflow run' (which takes a registered workflow-id) —
   'workflow execute' accepts a spec file path and routes through the full
   run pipeline, identical to `miniforge run <spec>`."
  (:require
   [babashka.fs :as fs]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.main.commands.intervention-outcome :as outcome]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.main.util :as util]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.main.commands.run :as cmd-run]
   [ai.miniforge.cli.worktree :as worktree]
   [ai.miniforge.dag-executor.interface :as gc-queue]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.workflow.interface :as workflow]))

;------------------------------------------------------------------------------ Layer 0

;; Helpers
(def ^{:stratum 0} ^:private exit-code-error
  "Process exit code signalling command failure (non-zero)."
  1)

(def ^{:stratum 0} ^:private cancel-confirm-ms
  "How long `workflow cancel` waits for the run to apply its request. The
   run's operator consumer polls once a second, so this spans several
   polls."
  10000)

(def ^{:stratum 0} ^:private cancel-poll-ms
  "How often `workflow cancel` reads the run's events while it waits."
  250)

(defn- ^{:stratum 0} operator-principal
  "Identity stamped on interventions this CLI requests. The OS account
   is the only principal the CLI actually knows; naming the binary
   instead would put an unattributable actor on the audit stream."
  []
  (or (System/getProperty "user.name")
      (app-config/binary-name)))

(defn- ^{:stratum 0} read-event-lines
  "Read all non-blank EDN lines from a workflow event file."
  [event-file]
  (try
    (->> (slurp event-file)
         str/split-lines
         (remove str/blank?)
         (keep #(try (edn/read-string %) (catch Exception _ nil))))
    (catch Exception _ [])))

(defn ^{:stratum 0} derive-status
  "Derive a workflow status label from its event stream."
  [events]
  (let [by-type (group-by :event/type events)]
    (cond
      (seq (get by-type :workflow/completed)) "completed"
      (seq (get by-type :workflow/failed))    "failed"
      (seq (get by-type :workflow/started))   "running"
      :else                                   "unknown")))

(defn- ^{:stratum 0} colorize-status [s]
  (case s
    "completed" (display/style s :foreground :green)
    "failed"    (display/style s :foreground :red)
    (display/style s :foreground :yellow)))

;; Command implementations
(defn ^{:stratum 0} workflow-execute-cmd
  "Execute a workflow from a spec file (alias for `run <spec>`).

   Routes through the same pipeline as `miniforge run <spec>`:
   parses the spec, validates, selects workflow type, and executes."
  [opts]
  (let [{:keys [spec]} opts]
    (if-not spec
      (shared/usage-error! :workflow-cmd/execute-usage "workflow execute <spec-file>")
      (cmd-run/run-cmd opts))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} workflow-inspect-cmd
  "Print a Mermaid stateDiagram-v2 of the compiled execution machine
   for a workflow EDN file. Phase 6 of the FSM RFC — visual audit of
   the verdict-driven guarded `:phase/fail` array shape, including the
   per-transition guard and action keywords.

   Usage:
     mf workflow inspect <workflow.edn>

   The EDN file must contain a workflow map with `:workflow/id` and
   `:workflow/pipeline`. Output is plain Mermaid text — pipe through
   `pbcopy` and paste into a Markdown renderer, or redirect to a file
   and open in an IDE preview."
  [opts]
  (let [{:keys [path]} opts]
    (if-not path
      (shared/usage-error! :workflow-cmd/inspect-usage
                           "workflow inspect <workflow.edn>")
      (if-not (fs/exists? path)
        (do (display/print-error
             (messages/t :workflow-cmd/inspect-not-found {:path path}))
            (shared/exit! exit-code-error))
        (try
          (let [workflow-edn (-> path slurp edn/read-string)
                machine      (workflow/compile-execution-machine workflow-edn)]
            (println (workflow/machine->mermaid machine)))
          (catch Exception e
            (display/print-error
             (messages/t :workflow-cmd/inspect-failed {:error (ex-message e)}))
            (shared/exit! exit-code-error)))))))

(defn ^{:stratum 1} workflow-status-cmd
  "Show the status of a workflow by ID.

   Reads the workflow's event file from the events directory and
   reconstructs the current state from the event stream."
  [opts]
  (let [{:keys [id]} opts]
    (if-not id
      (shared/usage-error! :workflow-cmd/status-usage "workflow status <id>")
      (let [events-dir (app-config/events-dir)
            event-file (str events-dir "/" id ".edn")]
        (if-not (fs/exists? event-file)
          (do (display/print-error (messages/t :workflow-cmd/status-not-found {:id id}))
              (shared/exit! exit-code-error))
          (let [events  (read-event-lines event-file)
                status  (derive-status events)
                started (first (filter #(= :workflow/started (:event/type %)) events))
                failed  (first (filter #(= :workflow/failed (:event/type %)) events))
                phases  (->> events
                             (filter #(= :workflow/phase-completed (:event/type %)))
                             (mapv #(select-keys % [:workflow/phase :phase/outcome :phase/duration-ms])))]
            (println (messages/t :workflow-history/unverified))
            (display/render-detail
             {:header        :workflow-cmd/status-header
              :header-params {:id id}
              :fields        [[:wf/status  :workflow-cmd/status-status  {:transform colorize-status}]
                              [:wf/started :workflow-cmd/status-started]
                              [:wf/error   :workflow-cmd/status-error]]}
             {:wf/status  status
              :wf/started (:event/timestamp started)
              :wf/error   (when failed (get failed :workflow/failure-reason "unknown"))})
            ;; Phases: custom rendering for per-phase check/cross marks
            (when (seq phases)
              (println (messages/t :workflow-cmd/status-phases))
              (doseq [{phase :workflow/phase outcome :phase/outcome dur :phase/duration-ms} phases]
                (let [ok? (= :success outcome)]
                  (println (str "    "
                                (display/style (if ok? "✓" "✗") :foreground (if ok? :green :red))
                                " " (name phase)
                                (when dur (str "  (" dur "ms)"))))))
              (println))))))))

(defn ^{:stratum 1} workflow-cancel-cmd
  "Cancel a running workflow by requesting a `:cancel` intervention, and
   report whether the run applied it.

   Writes a `:supervisory/intervention-requested` event into
   `{events-dir}/operator/` — the same governed channel the console and
   the TUI use. Writing only queues the request: the operator consumer
   of the process running that workflow applies it, flips the run's
   control state, and records each lifecycle step in the run's event
   directory. This command waits up to `cancel-confirm-ms` for that
   record. It exits 0 only when the cancel was applied and verified. A
   failed lifecycle exits non-zero with its reason, without claiming the
   cancel had no effect (the stop flag can be set before a later step
   fails). No terminal record in time (a wrong id, a run that has ended,
   another MINIFORGE_HOME, or a run with no file sink) exits non-zero
   and says the outcome is unknown. (Pre-D-4 this wrote
   an ungoverned `.edn` command file whose legacy verb was `stop`; the
   intervention vocabulary names the same operation `:cancel`.)"
  [opts]
  (let [{:keys [id]} opts]
    (if-not id
      (shared/usage-error! :workflow-cmd/cancel-usage "workflow cancel <id>")
      (try
        (let [events-dir (es/default-events-dir)
              requested-at (System/currentTimeMillis)
              result (es/request-intervention!
                      {:intervention/type :cancel
                       :intervention/target-type :workflow
                       :intervention/target-id (str id)
                       :intervention/requested-by (operator-principal)
                       :intervention/request-source :cli
                       :events-dir events-dir})
              seconds (quot cancel-confirm-ms 1000)]
          (if (anomaly/anomaly? result)
            ;; Non-zero exit on failure: a cancel that never reached the
            ;; operator dir must not look like success to a script.
            (do (display/print-error (messages/t :workflow-cmd/cancel-failed
                                                 {:error (:anomaly/message result)}))
                (shared/exit! exit-code-error))
            (do
              (println (messages/t :workflow-cmd/cancel-requested {:id id :seconds seconds}))
              (let [seen (outcome/await-transition
                          {:events-dir events-dir
                           :workflow-id (str id)
                           :intervention-id (:intervention/id result)
                           :since-ms requested-at
                           :timeout-ms cancel-confirm-ms
                           :poll-ms cancel-poll-ms})
                    state (:intervention/state seen)]
                (case state
                  :verified
                  (display/print-success (messages/t :workflow-cmd/cancel-applied {:id id}))

                  (:failed :rejected)
                  (do (display/print-error
                       (messages/t :workflow-cmd/cancel-failed-lifecycle
                                   {:id id
                                    :reason (get seen :intervention/reason (name state))}))
                      (shared/exit! exit-code-error))

                  ;; Nothing terminal in time: usually no process consumed
                  ;; the request, but a run with no file sink applies it
                  ;; without a record this command can read.
                  (do (display/print-error
                       (messages/t :workflow-cmd/cancel-outcome-unknown {:id id :seconds seconds}))
                      (shared/exit! exit-code-error)))))))
        (catch Exception e
          (display/print-error (messages/t :workflow-cmd/cancel-failed
                                           {:error (ex-message e)}))
          (shared/exit! exit-code-error))))))

(defn ^{:stratum 1} workflow-gc-scratch-cmd
  "Scan the scratch-ref GC queue and delete refs older than `max-age-days`.

   Reads `~/.miniforge/scratch-gc-queue.edn`, removes entries whose
   `:finished-at` is older than `max-age-days` days (default 7), and calls
   `gc-scratch-refs!` on the current git repository for those stale entries.

   Options:
   - `:max-age-days` integer — age threshold in days (default 7; 0 = immediate)
   - `:repo-path`    string  — parent git repo path (default: current repo root)"
  [opts]
  (let [max-age-days (get opts :max-age-days gc-queue/gc-default-max-age-days)
        repo-root    (or (:repo-path opts) (worktree/worktree-root))]
    (if-not repo-root
      (do
        (display/print-error (messages/t :workflow-cmd/gc-scratch-no-repo))
        (shared/exit! exit-code-error))
      (let [result (gc-queue/run-deferred-gc! repo-root max-age-days)]
        (if (gc-queue/ok? result)
          (let [{:keys [pruned remaining gc-result]} (gc-queue/unwrap result)
                deleted-count (count (:deleted gc-result))]
            (println (messages/t :workflow-cmd/gc-scratch-success
                                 {:pruned    pruned
                                  :deleted   deleted-count
                                  :remaining remaining})))
          (do
            (display/print-error
             (messages/t :workflow-cmd/gc-scratch-failed
                         {:error (get-in result [:error :message] "unknown error")}))
            (shared/exit! exit-code-error)))))))

(defn ^{:stratum 1} workflow-gc-checkpoints-cmd
  "Delete checkpoint directories under the checkpoint root (default
   <miniforge-home>/checkpoints; `--root` names another) unchanged for
   `--max-age-days` days (default 30). A pinned run, a run whose manifest
   does not read, and a run whose events are still live are kept. Takes
   the dispatch map (or bare opts), so the dispatch table calls it
   directly. Exits 1 on a bad age, a refused root (MINIFORGE_HOME set and
   the configured root outside it, without `--root`) or a failed delete."
  [m]
  (let [{:keys [max-age-days root]} (util/get-opts m)]
    (if (and (some? max-age-days) (neg? max-age-days))
      (do (display/print-error (messages/t :workflow-cmd/gc-checkpoints-bad-age
                                           {:days max-age-days}))
          (shared/exit! exit-code-error))
      (let [{:keys [deleted kept failures] :as result}
            (workflow/gc-checkpoints! (cond-> {}
                                        max-age-days (assoc :max-age-days max-age-days)
                                        root (assoc :checkpoint/root root)))]
        (if (anomaly/anomaly? result)
          (do (display/print-error (:anomaly/message result))
              (shared/exit! exit-code-error))
          (do
            (doseq [run-id (:unreadable kept)]
              (display/print-info (messages/t :workflow-cmd/gc-checkpoints-unreadable {:run-id run-id})))
            (println (messages/t :workflow-cmd/gc-checkpoints-success
                                 {:deleted (count deleted)
                                  :kept (reduce + 0 (map count (vals kept)))
                                  :root (:checkpoint/root result)}))
            (when (seq failures)
              (doseq [failure failures]
                (display/print-error (:anomaly/message failure)))
              (shared/exit! exit-code-error))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Test workflow status
  (workflow-status-cmd {:id "some-uuid"})

  ;; Test workflow cancel
  (workflow-cancel-cmd {:id "some-uuid"})

  ;; Test GC scratch (run with max-age=0 to wipe all refs immediately)
  (workflow-gc-scratch-cmd {:max-age-days 0})

  :end)
