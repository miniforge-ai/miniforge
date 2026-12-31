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
(ns ai.miniforge.cli.main
  "CLI entry point for MiniForge Core and product CLIs.

   Provides commands for:
   - run      : Execute workflows from spec files
   - workflow : Workflow lifecycle (execute, status, list, cancel)
   - status   : Show workflow status
   - fleet    : Multi-repo management (start, stop, status, add, remove, watch, prs)
   - pr       : PR operations (list, review, respond, merge)
   - policy   : Policy pack management (list, show, install)
   - evidence : Evidence bundle management (show, export, list)
   - artifact : Artifact management (provenance, list)
   - etl      : ETL pipeline commands (repo)
   - config   : Configuration management
   - doctor   : System health check
   - update   : Update to the latest release
   - version  : Version information

   Note: This is designed to run in Babashka. Malli is bundled with
   Babashka, so schema validation is available here; what we avoid in
   this ns are requires that pull in components with truly BB-hostile
   transitive deps (e.g. native JNI), preferring lightweight dispatch
   to fuller JVM code paths when the CLI only needs thin orchestration."
  (:require
   [babashka.cli :as cli]
   [clojure.string :as str]
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.catalog.command :as catalog]
   [ai.miniforge.cli.catalog.worker :as catalog-worker]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner :as workflow-runner]
   [ai.miniforge.cli.workflow-runner.help :as wr-help]
   [ai.miniforge.cli.workflow-runner.help.registry :as wr-help-registry]
   [ai.miniforge.cli.config :as config]
   [ai.miniforge.cli.observability :as observability]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.main.util :as util]
   [ai.miniforge.cli.main.launchers :as launchers]
   [ai.miniforge.cli.main.parse-errors :as parse-errors]
   [ai.miniforge.cli.main.status.history :as status-history]
   [ai.miniforge.cli.main.status.presentation :as status-presentation]
   [ai.miniforge.cli.main.status.summary :as status-summary]
   [ai.miniforge.cli.main.version :as version]
   [ai.miniforge.cli.main.commands.hook-eval :as cmd-hook-eval]
   [ai.miniforge.cli.main.commands.run :as cmd-run]
   [ai.miniforge.cli.main.commands.shared :as cmd-shared]
   [ai.miniforge.cli.main.commands.monitoring :as cmd-monitoring]
   [ai.miniforge.cli.main.commands.fleet :as cmd-fleet]
   [ai.miniforge.cli.main.commands.pr :as cmd-pr]
   [ai.miniforge.cli.main.commands.pr-policy-respond :as cmd-pr-policy]
   [ai.miniforge.cli.main.commands.pr-resume-dispatcher :as cmd-pr-resume]
   [ai.miniforge.cli.main.commands.pr-review-monitor :as cmd-pr-review-monitor]
   [ai.miniforge.cli.main.commands.control-plane :as cmd-cp]
   [ai.miniforge.cli.main.commands.operator-serve :as cmd-operator-serve]
   [ai.miniforge.cli.main.commands.scan :as cmd-scan]
   [ai.miniforge.cli.main.commands.webhook-serve :as cmd-webhook]
   [ai.miniforge.cli.main.commands.init :as cmd-init]
   [ai.miniforge.cli.main.commands.worktree :as cmd-worktree]
   [ai.miniforge.cli.main.commands.runtime :as cmd-runtime]
   [ai.miniforge.cli.main.commands.doctor :as cmd-doctor]
   [ai.miniforge.cli.main.commands.update :as cmd-update]
   [ai.miniforge.cli.update.check :as update-check]
   ;; N5 command modules
   [ai.miniforge.cli.main.commands.workflow-commands :as cmd-workflow]
   [ai.miniforge.cli.main.commands.policy :as cmd-policy]
   [ai.miniforge.cli.main.commands.evidence :as cmd-evidence]
   [ai.miniforge.cli.main.commands.artifact-cmds :as cmd-artifact]
   [ai.miniforge.cli.main.commands.etl :as cmd-etl]
   ;; GROUP 3b: timeline-based events show
   [ai.miniforge.cli.main.commands.events :as cmd-events]
   [ai.miniforge.mcp-context-server.interface :as mcp-context-server]
   [ai.miniforge.lsp-mcp-bridge.main :as lsp-bridge]
   [ai.miniforge.lsp-mcp-bridge.tasks :as lsp-tasks]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

;; ── Constants and pure helpers ──────────────────────────────────────────────
(defn- ^{:stratum 0} login?
  "True when `s` can name a GitHub login: a string with at least one
   character and no whitespace, which no login holds. The spec validates
   `pr review-monitor --reviewer` with it."
  [s]
  (and (string? s) (some? (re-matches #"\S+" s))))

(defn ^{:stratum 0} workflow-list-cmd [_m] (workflow-runner/list-workflows!))

(defn ^{:stratum 0} chain-list-cmd [_m] (workflow-runner/list-chains!))

(defn ^{:stratum 0} logs-list-cmd [_m] (observability/handle-logs {:subcommand "list"}))

(defn ^{:stratum 0} events-list-cmd [_m] (observability/handle-events {:subcommand "list"}))

(defn ^{:stratum 0} worktree-cmd [m] (cmd-worktree/worktree-cmd m))

(defn ^{:stratum 0} runtime-info-cmd [m] (cmd-runtime/runtime-info-cmd m))

(defn ^{:stratum 0} runtime-run-cmd [m] (cmd-runtime/runtime-run-cmd m))

(defn ^{:stratum 0} hook-eval-cmd [m] (cmd-hook-eval/hook-eval-cmd m))

(defn ^{:stratum 0} lsp-mcp-bridge-cmd
  "Run the LSP-to-MCP bridge server (spawned by Claude Code/Desktop/Codex as MCP server).

   Reads MINIFORGE_PROJECT_DIR env for the project root. Invoked automatically
   by the MCP client; not intended for direct user use."
  [_m]
  (lsp-bridge/-main))

(defn ^{:stratum 0} lsp-status-cmd [_m]
  (lsp-tasks/status))

(defn ^{:stratum 0} lsp-install-cmd [m]
  (lsp-tasks/install (:args m)))

(defn ^{:stratum 0} lsp-setup-cmd [m]
  (lsp-tasks/setup (:args m)))

(defn ^{:stratum 0} help-cmd
  [_m]
  (let [binary-name (app-config/binary-name)
        description (app-config/description)
        command-lines (messages/t :help/command-lines)
        note (messages/t :help/note {:binary binary-name})
        tui-install (when-let [tui-package (app-config/tui-package)]
                      (messages/t :help/tui-install {:tui-package tui-package}))]
    (println (str "\n"
                  (messages/t :help/title {:binary binary-name
                                           :description description})
                  "\n\n"
                  (messages/t :help/usage {:binary binary-name})
                  "\n\n"
                  (str/join "\n" command-lines)
                  "\n\nNote:\n  "
                  note
                  (when tui-install
                    (str "\n  " tui-install))
                  "\n\nExamples:\n"
                  (str/join "\n" (map #(str "  " (app-config/command-string %))
                                      (app-config/help-examples)))
                  "\n"))))

;; TUI components loaded conditionally (only in JVM/jlink bundled runtime).
;; This is an optional composition seam: miniforge-core includes the CLI
;; without bundling the JVM TUI component.
(def ^{:stratum 0} tui-launcher
  (util/optional-composition-var 'ai.miniforge.tui-views.interface 'start-standalone-tui!))

(defn ^{:stratum 0} doctor-cmd [m] (cmd-doctor/doctor-cmd (util/get-opts m)))

;; Config commands — one-liner delegates
(defn ^{:stratum 0} config-init-cmd [m] (config/cmd-init (util/get-opts m)))

(defn ^{:stratum 0} config-list-cmd [m] (config/cmd-list (util/get-opts m)))

(defn ^{:stratum 0} config-get-cmd [m] (config/cmd-get (util/get-opts m)))

(defn ^{:stratum 0} config-set-cmd [m] (config/cmd-set (util/get-opts m)))

(defn ^{:stratum 0} config-edit-cmd [m] (config/cmd-edit (util/get-opts m)))

(defn ^{:stratum 0} config-reset-cmd [m] (config/cmd-reset (util/get-opts m)))

(defn ^{:stratum 0} config-backends-cmd [m] (config/cmd-backends (util/get-opts m)))

(defn ^{:stratum 0} config-backend-cmd [m] (config/cmd-backend (util/get-opts m)))

(defn ^{:stratum 0} config-validate-cmd [m] (config/cmd-validate (util/get-opts m)))

;; Workflow commands
(defn ^{:stratum 0} workflow-run-cmd
  "Exits 1 when the workflow id is missing, when the run throws, and when
   it ends in anything but success (see `cmd-run/finish!`)."
  [m]
  (let [{:keys [workflow-id version input input-json output quiet dashboard-url]} (util/get-opts m)]
    (if-not workflow-id
      (cmd-shared/usage-error! :workflow-run/usage "workflow run <workflow-id> [options]")
      (cmd-run/finish!
       (try
         (workflow-runner/run-workflow!
          (keyword (str/replace workflow-id #"^:" ""))
          {:version (or version "latest")
           :input input
           :input-json input-json
           :output (or output :pretty)
           :quiet (boolean quiet)
           :dashboard-url dashboard-url})
         (catch Exception e
           ;; A throw+ anomaly's ex-message is slingshot's "throw+: {...}"
           ;; wrapper around the whole map; print the anomaly's message.
           (display/print-error (messages/t :workflow-run/failed
                                            {:error (or (:anomaly/message (ex-data e))
                                                        (ex-message e))}))
           nil))))))

;; Workflow subcommands — spec-driven execution and lifecycle (N5)
(defn ^{:stratum 0} workflow-execute-cmd [m] (cmd-workflow/workflow-execute-cmd (util/get-opts m)))

(defn ^{:stratum 0} workflow-inspect-cmd [m] (cmd-workflow/workflow-inspect-cmd (util/get-opts m)))

(defn ^{:stratum 0} workflow-status-cmd  [m] (cmd-workflow/workflow-status-cmd  (util/get-opts m)))

(defn ^{:stratum 0} workflow-cancel-cmd  [m] (cmd-workflow/workflow-cancel-cmd  (util/get-opts m)))

(defn ^{:stratum 0} workflow-gc-scratch-cmd [m] (cmd-workflow/workflow-gc-scratch-cmd (util/get-opts m)))

;; Chain commands
(defn ^{:stratum 0} chain-run-cmd
  "Exits 1 when the chain id is missing, when the chain throws, and when
   it ends in anything but success (see `cmd-run/finish!`)."
  [m]
  (let [{:keys [chain-id version spec input-json quiet]} (util/get-opts m)]
    (if-not chain-id
      (cmd-shared/usage-error! :chain-run/usage "chain run <chain-id> [options]")
      (cmd-run/finish!
       (try
         (workflow-runner/run-chain!
          (keyword (str/replace chain-id #"^:" ""))
          {:version (or version "latest")
           :spec spec
           :input-json input-json
           :quiet (boolean quiet)})
         (catch Exception e
           ;; A throw+ anomaly's ex-message is slingshot's "throw+: {...}"
           ;; wrapper around the whole map; print the anomaly's message.
           (display/print-error (messages/t :chain-run/failed
                                            {:error (or (:anomaly/message (ex-data e))
                                                        (ex-message e))}))
           nil))))))

;; Observability commands
(defn ^{:stratum 0} logs-tail-cmd [m] (observability/handle-logs (assoc (util/get-opts m) :subcommand "tail")))

(defn ^{:stratum 0} events-tail-cmd [m] (observability/handle-events (assoc (util/get-opts m) :subcommand "tail")))

(defn ^{:stratum 0} events-show-cmd
  "Render a human-readable timeline for a workflow from the local event log.
   Delegates to the GROUP 3b events command module."
  [m]
  (cmd-events/events-show-cmd (util/get-opts m)))

;; Delegated commands
(defn ^{:stratum 0} run-cmd [m] (cmd-run/run-cmd (util/get-opts m)))

(defn ^{:stratum 0} resume-cmd
  "First-class `mf resume <workflow-id>` subcommand. The `<workflow-id>`
   can be passed positionally, or via `--workflow-id`/`-w` / the legacy
   `--resume`/`-r` flag (kept so existing docs keep working).

   Exits 1 when the id is missing, when the resume throws (reported on
   stderr, not as a stack trace) and when the resumed run ends in
   anything but success. resume-workflow returns nil only after reporting
   the run already complete, a no-op success."
  [m]
  (let [opts (util/get-opts m)
        args (:args m)
        wf-id (or (:workflow-id opts)
                  (:resume opts)
                  (first args))]
    (if (str/blank? (str wf-id))
      (do (display/print-error (messages/t :resume/missing-workflow-id))
          (cmd-shared/exit! cmd-shared/usage-exit-code))
      (some-> (cmd-run/resume-reporting-failure wf-id opts) cmd-run/finish!))))

(defn ^{:stratum 0} scan-cmd [m] (cmd-scan/scan-cmd (util/get-opts m)))

(defn ^{:stratum 0} init-cmd [m] (cmd-init/init-cmd (util/get-opts m)))

(defn ^{:stratum 0} web-cmd [m] (cmd-monitoring/web-cmd (util/get-opts m)))

(defn ^{:stratum 0} tui-cmd [m] (cmd-monitoring/tui-cmd (util/get-opts m)))

(defn ^{:stratum 0} fleet-start-cmd [m] (cmd-fleet/fleet-start-cmd (util/get-opts m)))

(defn ^{:stratum 0} fleet-stop-cmd [m] (cmd-fleet/fleet-stop-cmd (util/get-opts m)))

(defn ^{:stratum 0} fleet-status-cmd [m] (cmd-fleet/fleet-status-cmd (util/get-opts m) config/default-user-config-path config/default-config))

(defn ^{:stratum 0} fleet-add-cmd [m] (cmd-fleet/fleet-add-cmd (util/get-opts m) config/default-user-config-path config/default-config))

(defn ^{:stratum 0} fleet-remove-cmd [m] (cmd-fleet/fleet-remove-cmd (util/get-opts m) config/default-user-config-path config/default-config))

(defn ^{:stratum 0} fleet-watch-cmd [m] (cmd-fleet/fleet-watch-cmd (util/get-opts m)))

(defn ^{:stratum 0} fleet-prs-cmd [m] (cmd-fleet/fleet-prs-cmd (util/get-opts m) config/default-user-config-path config/default-config))

(defn ^{:stratum 0} pr-list-cmd [m]
  (cmd-pr/pr-list-cmd (util/get-opts m)
                      (fn [config-path]
                        (cmd-fleet/load-config config-path config/default-user-config-path config/default-config))))

(defn ^{:stratum 0} pr-review-cmd [m] (cmd-pr/pr-review-cmd (util/get-opts m)))

(defn ^{:stratum 0} pr-respond-cmd [m] (cmd-pr/pr-respond-cmd (util/get-opts m)))

(defn ^{:stratum 0} pr-merge-cmd [m] (cmd-pr/pr-merge-cmd (util/get-opts m)))

(defn ^{:stratum 0} pr-monitor-cmd [m] (cmd-pr/pr-monitor-cmd (util/get-opts m)))

(defn ^{:stratum 0} webhook-serve-cmd [m] (cmd-webhook/webhook-serve-cmd (util/get-opts m)))

(defn ^{:stratum 0} pr-review-monitor-cmd [m] (cmd-pr-review-monitor/pr-review-monitor-cmd (util/get-opts m)))

(defn ^{:stratum 0} pr-resume-dispatcher-cmd [m] (cmd-pr-resume/pr-resume-dispatcher-cmd (util/get-opts m)))

(defn ^{:stratum 0} pr-policy-respond-cmd [m] (cmd-pr-policy/pr-policy-respond-cmd (util/get-opts m)))

;; Control Plane commands
(defn ^{:stratum 0} cp-status-cmd [m] (cmd-cp/status-cmd (util/get-opts m)))

(defn ^{:stratum 0} cp-decisions-cmd [m] (cmd-cp/decisions-cmd (util/get-opts m)))

(defn ^{:stratum 0} cp-resolve-cmd [m] (cmd-cp/resolve-cmd (util/get-opts m)))

(defn ^{:stratum 0} cp-terminate-cmd [m] (cmd-cp/terminate-cmd (util/get-opts m)))

;; Operator channel — the runnerless intervention consumer
(defn ^{:stratum 0} operator-serve-cmd [m] (cmd-operator-serve/serve-cmd (util/get-opts m)))

;; Policy commands (N5)
(defn ^{:stratum 0} policy-list-cmd    [m] (cmd-policy/policy-list-cmd    (util/get-opts m)))

(defn ^{:stratum 0} policy-show-cmd    [m] (cmd-policy/policy-show-cmd    (util/get-opts m)))

(defn ^{:stratum 0} policy-install-cmd [m] (cmd-policy/policy-install-cmd (util/get-opts m)))

;; Evidence commands (N5)
(defn ^{:stratum 0} evidence-list-cmd   [m] (cmd-evidence/evidence-list-cmd   (util/get-opts m)))

(defn ^{:stratum 0} evidence-show-cmd   [m] (cmd-evidence/evidence-show-cmd   (util/get-opts m)))

(defn ^{:stratum 0} evidence-export-cmd [m] (cmd-evidence/evidence-export-cmd (util/get-opts m)))

;; Artifact commands (N5)
(defn ^{:stratum 0} artifact-list-cmd       [m] (cmd-artifact/artifact-list-cmd       (util/get-opts m)))

(defn ^{:stratum 0} artifact-provenance-cmd [m] (cmd-artifact/artifact-provenance-cmd (util/get-opts m)))

;; ETL commands (N5)
(defn ^{:stratum 0} etl-repo-cmd     [m] (cmd-etl/etl-repo-cmd     (util/get-opts m)))

(defn ^{:stratum 0} etl-run-cmd      [m] (cmd-etl/etl-run-cmd      (util/get-opts m)))

(defn ^{:stratum 0} etl-list-cmd     [m] (cmd-etl/etl-list-cmd     (util/get-opts m)))

(defn ^{:stratum 0} etl-validate-cmd [m] (cmd-etl/etl-validate-cmd (util/get-opts m)))

(defn ^{:stratum 0} etl-registry-cmd [m] (cmd-etl/etl-registry-cmd (util/get-opts m)))

(defn ^{:stratum 0} context-server-cmd
  "Run the MCP context server (internal — spawned as subprocess by the agent).

   Reads JSON-RPC 2.0 from stdin, serves context_read/context_grep/context_glob
   from a pre-populated cache with filesystem fallback, plus context_write and
   context_edit, which change files in --workdir (the agent's worktree).
   Invoked automatically; not intended for direct user use."
  [m]
  (let [{:keys [artifact-dir source-root workdir]} (util/get-opts m)]
    (mcp-context-server/start-server artifact-dir source-root workdir)))

(defn ^{:stratum 0} status-cmd [m]
  (try+
    (if-let [workflow-id (:workflow-id (util/get-opts m))]
      (status-presentation/print-workflow (status-summary/read-workflow (str workflow-id)))
      (status-presentation/print-all (status-history/newest-first)))
    (catch InterruptedException interrupted
      (.interrupt (Thread/currentThread))
      (throw interrupted))
    (catch Error fatal (throw fatal))
    (catch Object failure
      (display/print-error (messages/t :status/read-failed
                                       {:message (util/caught-message failure (:throwable &throw-context))}))
      (cmd-shared/exit! 1))))

(defn ^{:stratum 0} version-cmd [_m] (version/print!))

(defn ^{:stratum 0} update-cmd [m] (cmd-update/update-cmd (util/get-opts m)))

(def ^{:stratum 0} web-launcher (launchers/optional-web-launcher))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} tui-available? (some? tui-launcher))

(def ^{:stratum 1} web-available? (some? web-launcher))

;; CLI dispatch
(def ^{:stratum 1} dispatch-table
  [{:cmds ["version"] :fn version-cmd}
   {:cmds ["update"]
    :fn update-cmd
    :restrict true
    :spec {:rollback {:coerce :boolean}}}
   {:cmds ["doctor"]
    :fn doctor-cmd
    :restrict true
    :spec {:backend        {:coerce :keyword :alias :b}
           :execution-mode {:coerce :keyword :alias :m}}}
   {:cmds ["help"]    :fn help-cmd}
   {:cmds []          :fn (parse-errors/help-unless-unknown help-cmd)}  ; default

   ;; Tool-use supervision hook (Claude PreToolUse)
   {:cmds ["hook-eval"]
    :fn hook-eval-cmd
    :spec {:role {:coerce :keyword}
           :root {}}}

   ;; MCP context server (internal — spawned as subprocess by agent)
   {:cmds ["context-server"]
    :fn context-server-cmd
    :spec {:artifact-dir {:alias :a :require true}
           :source-root  {:alias :s}
           :workdir      {:alias :w}}}

   ;; LSP-to-MCP bridge server (internal — spawned by Claude Code/Desktop/Codex)
   {:cmds ["lsp-mcp-bridge"]
    :fn lsp-mcp-bridge-cmd}

   ;; LSP management commands (user-facing)
   {:cmds ["lsp" "status"] :fn lsp-status-cmd}
   {:cmds ["lsp" "install"] :fn lsp-install-cmd}
   {:cmds ["lsp" "setup"] :fn lsp-setup-cmd}

   ;; Init command — repo analysis and config generation
   {:cmds ["init"]
    :fn init-cmd
    :args->opts [:repo]}

   ;; Worktree helpers
   {:cmds ["worktree"]
    :fn worktree-cmd
    :spec {:path {:alias :p}}}

   ;; Runtime adapter (N11-delta Phase 3) — info / pass-through run
   {:cmds ["runtime" "info"] :fn runtime-info-cmd}
   {:cmds ["runtime" "run"]  :fn runtime-run-cmd}

   ;; Scan command — compliance scanner
   {:cmds ["scan"]
    :fn scan-cmd
    :args->opts [:repo]
    :restrict true
    :spec {:pack      {:alias :p}
           :rules     {:alias :r}
           :since     {:alias :s}
           ;; no :default: `scan` refuses a --standards path that is not a
           ;; directory, so it must see whether the user named one
           :standards {:default-desc "standards/miniforge"}
           :execute   {:coerce :boolean :alias :x}
           :report    {:coerce :boolean :default true}
           :no-lint   {:coerce :boolean}
           :semantic  {:coerce :boolean}}}

   ;; Run command. The spec declares every option run-cmd or its delegates
   ;; read: the spec workflow, the plan executor (--quiet) and, with
   ;; --resume, resume-workflow (--quiet, --run-id, --correlation-id,
   ;; --from-phase, --no-pr), the same flags `resume` declares.
   {:cmds ["run"]
    :fn run-cmd
    :args->opts [:spec]
    :restrict true
    :spec {:interactive     {:coerce :boolean :alias :i}
           :worktree        {:alias :w}
           :resume          {:alias :r}
           :backend         {:coerce :keyword :alias :b}
           :execution-mode  {:coerce :keyword :alias :m}
           :max-time        {:coerce :string}
           :no-pr           {:coerce :boolean}
           :quiet           {:coerce :boolean :alias :q}
           :run-id          {}
           :correlation-id  {}
           :from-phase      {:coerce :keyword}}}

   ;; Resume — first-class subcommand. Reuses `run --resume`'s
   ;; underlying logic through the workflow-resume component.
   {:cmds ["resume"]
    :fn resume-cmd
    :args->opts [:workflow-id]
    :restrict true
    :spec {:workflow-id {:alias :w}
           :resume      {:alias :r}
           :pin         {:coerce :boolean}
           :no-pr       {:coerce :boolean}
           :quiet       {:coerce :boolean :alias :q}
           :run-id      {}
           :correlation-id {}
           :from-phase  {:coerce :keyword}
           :force       {:coerce :boolean}}}

   ;; Status command
   {:cmds ["status"]
    :fn status-cmd
    :args->opts [:workflow-id]
    :restrict true}

   ;; Monitoring commands. `web` --port has no :default: a default here
   ;; would hide the config's [:dashboard :port] from web-cmd.
   {:cmds ["web"]
    :fn web-cmd
    :restrict true
    :spec {:port {:coerce :int :alias :p}
           :open {:coerce :boolean :alias :o}}}

   {:cmds ["tui"]
    :fn tui-cmd
    :spec {:debug {:coerce :boolean :alias :d :default false}}}

   ;; Workflow parent — `mf workflow --help` / `mf workflow` lists the
   ;; group's subcommands with their one-line summaries.
   {:cmds ["workflow"]
    :fn (parse-errors/help-unless-unknown
         (wr-help/group-handler wr-help-registry/workflow-group-help))}

   ;; Workflow commands (each subcommand carries a `--help` / `-h`
   ;; flag wired through `wr-help/handler-with-help`; the spec from
   ;; `wr-help-registry/subcommands` is the single source of truth for
   ;; the auto-generated flag table).
   {:cmds ["workflow" "run"]
    :fn (wr-help/handler-with-help :workflow-run workflow-run-cmd)
    :args->opts [:workflow-id]
    :restrict true
    :spec (wr-help-registry/spec-for :workflow-run)}

   {:cmds ["workflow" "list"]
    :fn (wr-help/handler-with-help :workflow-list workflow-list-cmd)
    :restrict true
    :spec (wr-help-registry/spec-for :workflow-list)}

   ;; Workflow subcommands — spec-driven execution and lifecycle (N5)
   {:cmds ["workflow" "execute"]
    :fn (wr-help/handler-with-help :workflow-execute workflow-execute-cmd)
    :args->opts [:spec]
    :spec (wr-help-registry/spec-for :workflow-execute)}

   {:cmds ["workflow" "status"]
    :fn (wr-help/handler-with-help :workflow-status workflow-status-cmd)
    :args->opts [:id]
    :restrict true
    :spec (wr-help-registry/spec-for :workflow-status)}

   {:cmds ["workflow" "inspect"]
    :fn (wr-help/handler-with-help :workflow-inspect workflow-inspect-cmd)
    :args->opts [:path]
    :restrict true
    :spec (wr-help-registry/spec-for :workflow-inspect)}

   {:cmds ["workflow" "cancel"]
    :fn (wr-help/handler-with-help :workflow-cancel workflow-cancel-cmd)
    :args->opts [:id]
    :restrict true
    :spec (wr-help-registry/spec-for :workflow-cancel)}

   {:cmds ["workflow" "gc-scratch"]
    :fn (wr-help/handler-with-help :workflow-gc-scratch workflow-gc-scratch-cmd)
    :restrict true
    :spec (wr-help-registry/spec-for :workflow-gc-scratch)}

   {:cmds ["workflow" "gc-checkpoints"]
    :fn (wr-help/handler-with-help :workflow-gc-checkpoints cmd-workflow/workflow-gc-checkpoints-cmd)
    :restrict true
    :spec (wr-help-registry/spec-for :workflow-gc-checkpoints)}

   ;; Chain parent — `mf chain --help` / `mf chain` lists the group's
   ;; subcommands with their one-line summaries.
   {:cmds ["chain"]
    :fn (parse-errors/help-unless-unknown
         (wr-help/group-handler wr-help-registry/chain-group-help))}

   ;; Chain commands
   {:cmds ["chain" "run"]
    :fn (wr-help/handler-with-help :chain-run chain-run-cmd)
    :args->opts [:chain-id]
    :restrict true
    :spec (wr-help-registry/spec-for :chain-run)}

   {:cmds ["chain" "list"]
    :fn (wr-help/handler-with-help :chain-list chain-list-cmd)
    :restrict true
    :spec (wr-help-registry/spec-for :chain-list)}

   ;; Config subcommands
   {:cmds ["config" "init"] :fn config-init-cmd}
   {:cmds ["config" "list"] :fn config-list-cmd}
   {:cmds ["config" "get"]  :fn config-get-cmd  :args->opts [:key]}
   {:cmds ["config" "set"]  :fn config-set-cmd  :args->opts [:key :value]}
   {:cmds ["config" "edit"] :fn config-edit-cmd}
   {:cmds ["config" "reset"] :fn config-reset-cmd}
   {:cmds ["config" "backends"] :fn config-backends-cmd}
   {:cmds ["config" "backend"] :fn config-backend-cmd :args->opts [:backend]}
   {:cmds ["config" "validate"] :fn config-validate-cmd}

   ;; Observability commands
   {:cmds ["logs" "tail"]
    :fn logs-tail-cmd
    :args->opts [:workflow-id]
    :restrict true
    :spec {:file {:alias :f}
           :lines {:coerce :int :alias :n :default 10}
           :follow {:coerce :boolean :default true}
           :all {:coerce :boolean}}}

   {:cmds ["logs" "list"]
    :fn logs-list-cmd}

   {:cmds ["events" "tail"]
    :fn events-tail-cmd
    :args->opts [:workflow-id]
    :restrict true
    :spec {:file {:alias :f}
           :lines {:coerce :int :alias :n :default 20}
           :follow {:coerce :boolean :default true}
           :filter {:coerce :keyword}
           :all {:coerce :boolean}}}

   {:cmds ["events" "list"]
    :fn events-list-cmd}

   {:cmds ["events" "show"]
    :fn events-show-cmd
    :args->opts [:workflow-id]
    :restrict true
    :spec {:gap-threshold {:coerce :int    :alias :g :default 60}
           :raw           {:coerce :boolean :alias :r :default false}}}

   ;; Fleet subcommands (daemon management + watch/prs — N5)
   {:cmds ["fleet" "start"]  :fn fleet-start-cmd}
   {:cmds ["fleet" "stop"]   :fn fleet-stop-cmd}
   {:cmds ["fleet" "status"] :fn fleet-status-cmd}
   {:cmds ["fleet" "add"]    :fn fleet-add-cmd    :args->opts [:repo]}
   {:cmds ["fleet" "remove"] :fn fleet-remove-cmd :args->opts [:repo]}
   {:cmds ["fleet" "watch"]  :fn fleet-watch-cmd}
   {:cmds ["fleet" "prs"]    :fn fleet-prs-cmd    :spec {:repo {:alias :r}}}

   ;; PR subcommands
   {:cmds ["pr" "list"]    :fn pr-list-cmd    :spec {:repo {:alias :r}}}
   {:cmds ["pr" "review"]  :fn pr-review-cmd  :args->opts [:url]
    :spec {:url       {:alias :u}
           :repo      {}
           :base      {:alias :b}
           ;; no :default, as for `scan`: a named --standards path that is not
           ;; a directory is refused, so the command must see whether one was named
           :standards {:default-desc "standards/miniforge"}
           :pack      {:alias :p}
           :rules     {:alias :r}
           :out       {:default "table"}
           :post      {:coerce :boolean}
           :pr-number {:coerce :long}}}
   {:cmds ["pr" "respond"] :fn pr-respond-cmd :args->opts [:url]
    :spec {:execution-mode {:coerce :keyword :alias :m}}}
   {:cmds ["pr" "merge"]   :fn pr-merge-cmd   :args->opts [:url]}
   {:cmds ["pr" "monitor"] :fn pr-monitor-cmd :restrict true
    :spec {:author        {:alias :a}
           :poll-interval {:alias :p}
           :repo          {}}}

   {:cmds ["webhook" "serve"] :fn webhook-serve-cmd :restrict true
    :spec {:triggers    {}
           :host        {}
           :port        {:coerce :long}
           :secret-file {}}}

   ;; N13 §2.2 Standards Reviewer auto-trigger (single-pass v0)
   {:cmds ["pr" "review-monitor"]
    :fn pr-review-monitor-cmd
    :restrict true
    :spec {:repo      {}
           :author    {:alias :a}
           ;; no :default: the gh login, resolved at run time; a bare
           ;; --reviewer, or one with whitespace, is a parse error
           :reviewer  {:coerce :string :validate login?}
           ;; no :default, as for `scan` and `pr review`
           :standards {:default-desc "standards/miniforge"}
           :pack      {:alias :p}
           :rules     {:alias :r}
           :once      {:coerce :boolean :default true}}}

   ;; N13 §2.7 Resume Signal Dispatcher (single-pass v0)
   {:cmds ["pr" "resume-dispatch"]
    :fn pr-resume-dispatcher-cmd
    :restrict true
    :spec {:repo {}
           :once {:coerce :boolean :default true}}}

   ;; N13 §2.5 Comment Response Agent — policy-eval (deterministic) path
   {:cmds ["pr" "policy-respond"]
    :fn pr-policy-respond-cmd
    :args->opts [:url]}

   ;; Control Plane subcommands
   {:cmds ["control-plane" "status"]    :fn cp-status-cmd}
   {:cmds ["control-plane" "decisions"] :fn cp-decisions-cmd}
   {:cmds ["control-plane" "resolve"]   :fn cp-resolve-cmd
    :args->opts [:decision-id :resolution]
    :restrict true
    :spec {:comment {:alias :c}}}
   {:cmds ["control-plane" "terminate"] :fn cp-terminate-cmd
    :args->opts [:agent-id]}

   ;; Operator channel — `control-plane` above is the dashboard's HTTP API
   {:cmds ["operator" "serve"] :fn operator-serve-cmd}

   ;; Policy pack commands (N5)
   {:cmds ["policy" "list"]    :fn policy-list-cmd}
   {:cmds ["policy" "show"]    :fn policy-show-cmd    :args->opts [:pack-id]}
   {:cmds ["policy" "install"] :fn policy-install-cmd :args->opts [:path]}

   ;; Evidence bundle commands (N5)
   {:cmds ["evidence" "list"]    :fn evidence-list-cmd}
   {:cmds ["evidence" "show"]    :fn evidence-show-cmd   :args->opts [:id]}
   {:cmds ["evidence" "export"]  :fn evidence-export-cmd :args->opts [:id :output-path]}

   ;; Artifact commands (N5)
   {:cmds ["artifact" "list"]       :fn artifact-list-cmd}
   {:cmds ["artifact" "provenance"] :fn artifact-provenance-cmd :args->opts [:id]}

   {:cmds ["catalog" "turn"] :fn catalog/turn! :restrict true
    :spec {:state {:require true} :source {:require true} :request {:require true} :retry-id {} :fresh-after-id {}}}

   {:cmds ["catalog" "execute"] :fn catalog-worker/execute! :restrict true
    :spec {:source {:require true} :request {:require true} :output {:require true}
           :retry-id {:coerce :string} :proposal-sha {:coerce :string}}}

   {:cmds ["catalog" "publish"] :fn catalog/publish! :restrict true
    :spec {:state {:require true} :source {:require true} :id {:require true}
           :result {:require true} :bundle {:require true}}}

   {:cmds ["catalog" "complete"] :fn catalog/complete! :restrict true
    :spec {:state {:require true} :source {:require true} :id {:require true} :receipts {:require true}}}
   ;; ETL commands (N5)
   {:cmds ["etl" "repo"]      :fn etl-repo-cmd     :args->opts [:url]}
   ;; The run id stays as typed: false or nil, read as data, would start a new run.
   {:cmds ["etl" "run"]       :fn etl-run-cmd      :args->opts [:pack]
    :spec {:recover {:coerce :string}}}
   {:cmds ["etl" "list"]      :fn etl-list-cmd     :args->opts [:paths]}
   {:cmds ["etl" "validate"]  :fn etl-validate-cmd :args->opts [:pack]}
   {:cmds ["etl" "registry"]  :fn etl-registry-cmd}])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main
  "CLI entry point. A command-line error exits 2: an unknown command lists
   the available ones, and a bad, unknown or missing option prints that
   command's usage (see `parse-errors`). A command group named without a
   subcommand lists its subcommands. Once a day, in a terminal, a newer
   release is named on stderr first (see `update-check`)."
  [& args]
  (update-check/notify! (:version (version/info)) args)
  (try+
    (cli/dispatch (mapv parse-errors/guard-entry dispatch-table) args)
    #_{:clj-kondo/ignore [:unresolved-symbol]}
    (catch [:type :org.babashka/cli :cause :no-match] data
      (parse-errors/handle-unknown-command! data))
    #_{:clj-kondo/ignore [:unresolved-symbol]}
    (catch [:type :org.babashka/cli :cause :input-exhausted] data
      (parse-errors/print-group-usage! data))
    #_{:clj-kondo/ignore [:unresolved-symbol]}
    (catch [:type :org.babashka/cli] data
      (parse-errors/handle-parse-error! data))))

(alter-var-root #'cmd-monitoring/*web-available?* (constantly web-available?))

(alter-var-root #'cmd-monitoring/*start-web-dashboard!* (constantly web-launcher))

;; Propagate TUI availability to monitoring commands
(alter-var-root #'cmd-monitoring/*tui-available?* (constantly tui-available?))

(alter-var-root #'cmd-monitoring/*start-standalone-tui!* (constantly tui-launcher))

(when tui-launcher
  (cmd-shared/register-optional-fn!
   'ai.miniforge.tui-views.interface/start-standalone-tui!
   tui-launcher))

(when-let [start-fleet-tui! (util/optional-composition-var 'ai.miniforge.tui-views.interface
                                                           'start-fleet-tui!)]
  (cmd-shared/register-optional-fn!
   'ai.miniforge.tui-views.interface/start-fleet-tui!
   start-fleet-tui!))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Test CLI dispatch
  (-main "help")
  (-main "version")
  (-main "doctor")
  (-main "web")
  (-main "tui")
  (-main "config" "init")
  (-main "config" "list")
  (-main "run" "test.spec.edn")

  :end)
