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
(ns ai.miniforge.agent.artifact-session
  "MCP artifact session management.

   Creates temporary directories with MCP config for the Claude CLI,
   allowing the inner LLM to submit structured artifacts via MCP tools
   instead of outputting raw EDN text.

   This namespace holds the session lifecycle and the `with-session`
   runners. The agent CLI config writers live in `artifact-session.cli-config`,
   output parsing in `artifact-session.parsing`, and output readers in
   `artifact-session.readers`. Aliases keep the moved definitions callers
   use under their names here, and this namespace calls them through the
   aliases, so redefining `artifact-session/<name>` still reaches it."
  (:require
   [ai.miniforge.agent.artifact-session.cli-config :as cli-config]
   [ai.miniforge.agent.artifact-session.parsing :as parsing]
   [ai.miniforge.agent.artifact-session.readers :as readers]
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [ai.miniforge.agent.messages :as msg]
   [ai.miniforge.agent.tool-supervisor :as tool-supervisor]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.llm.interface :as llm]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import
   [java.nio.file Files Path]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

;; Schema & session lifecycle
(def ^{:stratum 0} Session
  "Schema for an artifact session map."
  [:map
   [:dir [:string {:min 1}]]
   [:mcp-config-path [:string {:min 1}]]
   [:artifact-path [:string {:min 1}]]])

(def ^{:stratum 0} capsule-artifact-dir-prefix
  "A capsule session's writable directory, the context server's artifact
   dir: in the capsule's /tmp, outside the checkout, so `git add -A` there
   never stages it."
  "/tmp/miniforge-artifacts-")

(defn ^{:stratum 0} create-session!
  "Create a new artifact session with a temporary directory.

   Optionally accepts a workdir override (e.g., a git worktree path) for
   the pre-session snapshot. Defaults to the JVM's current working directory.

   Returns:
   - {:dir <path>, :mcp-config-path <path>, :artifact-path <path>}"
  ([] (create-session! nil))
  ([{:keys [workdir source-root]}]
   (let [dir (str (Files/createTempDirectory
                   "miniforge-artifact-"
                   (into-array FileAttribute [])))
         working-dir (or workdir (System/getProperty "user.dir"))
         config-path (str dir "/mcp-config.json")
         artifact-path (str dir "/artifact.edn")]
     {:dir dir
      :workdir working-dir
      ;; Tracks whether the caller explicitly provided a worktree path.
      ;; `run-session` gates the worktree-artifacts scan on this flag to
      ;; prevent the JVM CWD fallback (which may contain stale .miniforge/
      ;; artifacts from prior dogfood runs) from polluting the WARN signal.
      :explicit-workdir? (some? workdir)
      :config-root (or workdir dir)
      ;; Where the config root leads before the agent runs; cleanup
      ;; touches its config files only while it still leads there.
      :config-root-id (readers/path-identity (or workdir dir))
      :source-root source-root
      :mcp-config-path config-path
      :artifact-path artifact-path
      ;; `snapshot-working-dir` is anomaly-returning post-W7.2 cleanup —
      ;; a git failure now yields an `:anomaly/category :anomalies/fault`
      ;; map rather than throwing. The legacy try/catch only handled
      ;; thrown exceptions (e.g. `Process` invocation faults that escape
      ;; the wrapper); add an explicit anomaly check so a return-as-data
      ;; fault doesn't flow into `:pre-session-snapshot` and break
      ;; downstream diffing / changed-paths logic.
      :pre-session-snapshot (let [snap (try
                                         (file-artifacts/snapshot-working-dir working-dir)
                                         (catch Exception _ nil))]
                              (if (or (nil? snap) (anomaly/anomaly? snap))
                                (file-artifacts/empty-snapshot)
                                snap))
      ;; The role files already in an explicit worktree, by their bytes,
      ;; so `cleanup-session!` puts them back as they were.
      :pre-session-role-bytes (when workdir (readers/role-file-bytes workdir))})))

(defn ^{:stratum 0} write-context-cache!
  "Write context cache EDN to the session directory.

   The MCP artifact server loads this on startup and uses it as
   a read-through cache for context_read/context_grep/context_glob tools.

   Arguments:
   - session - Session map from create-session!
   - files   - Map of {relative-path content-string}
   - evict   - Paths whose bodies cached by earlier phases the server
               drops, so it reads them from disk, or nil

   Returns: session (for threading)"
  [session files evict]
  (when (or (seq files) (seq evict))
    (let [path (str (:dir session) "/context-cache.edn")]
      (spit path (pr-str (cond-> {:files files} (seq evict) (assoc :evict (vec evict)))))))
  session)

(defn ^{:stratum 0} write-capsule-context-cache!
  "Write context cache EDN inside the capsule via executor.
   Capsule variant of write-context-cache! for governed mode."
  [session files evict]
  (when (or (seq files) (seq evict))
    (let [path    (str (:dir session) "/context-cache.edn")
          content (pr-str (cond-> {:files files} (seq evict) (assoc :evict (vec evict))))]
      ((:exec! session) (:executor session) (:environment-id session)
                        (str "cat > " (file-artifacts/shell-quote path) " << 'CACHEEOF'\n" content "\nCACHEEOF")
                        {:workdir (:workdir session)})))
  session)

;; Capsule-aware session lifecycle (N11 §6.3-6.4)
(defn- ^{:stratum 0} missing-execute-fn!
  []
  (throw (ex-info "Capsule artifact sessions require :execution/execute-fn"
                  {:missing :execution/execute-fn
                   :component :agent/artifact-session})))

(defn- ^{:stratum 0} session-files-refusal
  "The failed LLM response a governed session returns, with catalog
   `message`, when its session files were not written: the agent CLI never
   started (`readers/allowlist-refused?` reads it as terminal)."
  [message data]
  {:success false
   :error   {:type "session-files-refused" :message message}
   :anomaly (anomaly/anomaly :fault message (assoc data :component :agent/artifact-session))})

(defn- ^{:stratum 0} refused-session-result
  "What `with-session` returns for a governed `session` refused before its
   CLI started (`:refusal`): nothing is read from the session."
  [session]
  {:llm-result (:refusal session) :artifact nil :worktree-artifacts {} :context-misses nil :context-reads nil
   :codex-answers nil :codex-answer-log :absent :pre-session-snapshot (:pre-session-snapshot session) :session-mode :capsule})

(defn- ^{:stratum 0} in-checkout?
  "True when `dir` is relative (the CLI resolves it in the checkout), or is
   the checkout `workdir` or under it, by normalized path elements."
  [dir workdir]
  (let [path #(.normalize (.toPath (java.io.File. (str %))))]
    (boolean (or (not (.isAbsolute ^Path (path dir))) (and workdir (.startsWith ^Path (path dir) ^Path (path workdir)))))))

(defn ^{:stratum 0} cleanup-capsule-session!
  "Remove the session's writable directory inside the capsule, then its
   session files (`:remove-session-files!`), also when the first throws an
   exception or is interrupted; a JVM Error propagates at once.

   Runs with the thread's interrupt flag cleared and sets it again
   afterwards. An interrupted agent call (the implement watchdog's kill)
   unwinds through here with the flag set, and the executor's wait on
   `docker exec` is interruptible, so the removal would otherwise stop
   before it ran."
  [session]
  (let [interrupted?   (Thread/interrupted)
        new-interrupt? (volatile! false)
        step!          (fn [f]
                         (try+
                           (f)
                           ;; JVM Errors stay fatal. A new interrupt is kept
                           ;; visible as the flag once both steps ran, without
                           ;; replacing the session outcome.
                           (catch Error fatal (throw fatal))
                           (catch InterruptedException _ (vreset! new-interrupt? true))
                           ;; `Object`, not `Exception`: try+ matches an ex-info
                           ;; by its data map, so a class selector would let it
                           ;; escape and replace the outcome of the session.
                           (catch Object _ nil))
                         ;; An executor that answers an interrupt as data sets
                         ;; the flag again; clear it so the next step runs.
                         (when (Thread/interrupted) (vreset! new-interrupt? true)))]
    (try
      (step! #((:exec! session) (:executor session) (:environment-id session)
                                (str "rm -rf " (file-artifacts/shell-quote (:dir session)))
                                {:workdir (:workdir session)}))
      (when-let [remove! (:remove-session-files! session)]
        (step! #(remove! (:executor session) (:environment-id session) (:session-id session))))
      (finally
        (when (or interrupted? @new-interrupt?)
          (.interrupt (Thread/currentThread)))))))

;; Session → MCP opts
(defn ^{:stratum 0} session->mcp-opts
  "Build the base MCP options map from a session for LLM chat calls.
   Callers merge role-specific keys (e.g. :model, :disallowed-tools, :workdir)."
  [session budget-usd max-turns]
  {:mcp-config        (:mcp-config-path session)
   :mcp-allowed-tools (:mcp-allowed-tools session)
   :supervision       (:supervision session)
   :budget-usd        budget-usd
   :max-turns         max-turns})

;; Unified session dispatch (N11 §6.3)
(defn ^{:stratum 0} governed?
  "True when the execution context requires governed (capsule) mode.
   Checks :execution/mode is :governed and executor + environment-id are present."
  [context]
  (and (= :governed (:execution/mode context))
       (some? (:execution/executor context))
       (some? (:execution/environment-id context))))

(defn- ^{:stratum 0} run-session
  "Execute body-fn with session, read artifacts, and clean up.
   Shared lifecycle for both host and capsule sessions.

   `read-outputs-fn` is the mode-specific session-outputs reader
   (`read-host-session-outputs` or `read-capsule-session-outputs`) and
   must return {:artifact :context-misses :context-reads :codex-answers
   :codex-answer-log}. Both modes surface all of them — the capsule
   reader batches them into one executor round-trip rather than
   dropping the context files.

   `:worktree-artifacts` is a map from role keyword to parsed artifact,
   read from <workdir>/.miniforge/<role>.edn. Container-promotion pattern —
   agents write their artifact into the worktree and the runtime picks it
   up here. Empty when no explicit worktree is available or no files were
   written.

   Scans all 5 phase roles (:plan :implement :verify :review :release)
   regardless of the current phase, before and after the session, and
   parses only the role files whose content the session wrote or changed.
   A role file can be on disk before the session (one the repository
   holds, or an earlier capsule session's); it is left out. On the host,
   `cleanup-session!` then puts the role files back as they were before
   the session, after they are read here.

   The worktree scan and WARN are gated on `:explicit-workdir?` to prevent
   the JVM CWD fallback (which may contain stale .miniforge/ artifacts from
   prior runs) from suppressing or emitting diagnostics when no real
   worktree was provided.

   Emits a WARN (not ERROR) only when BOTH the MCP artifact path and all
   worktree role files are empty — genuine 'nothing found' case. The
   warning names the scanned `.miniforge/` directory and the full list of
   role files probed so post-mortem readers can tell that several roles
   were attempted, not a single path. When the worktree-promoted artifact
   was written successfully, this check passes silently.

   Return map includes `:artifact` (the MCP-submitted artifact EDN, or nil)
   and `:worktree-artifacts` (map of role -> artifact for worktree-promoted
   files). A nil `:artifact` combined with an empty `:worktree-artifacts`
   is the machine-readable signal that no artifact was produced. Callers
   that key on phase output MUST treat this combination as a workflow fault
   - no artifact means the implementing agent did not deliver work product.

   A Cursor allowlist refusal (`readers/allowlist-refused?`) is terminal: Cursor
   never ran, so nothing is read from the session or the worktree, and an
   artifact already there, such as an old `.miniforge/plan.edn`, is never
   returned with the refusal."
  [session body-fn read-outputs-fn cleanup-fn mode]
  (try
    (let [workdir             (:workdir session)
          read-role-artifact  (readers/role-reader-for-mode mode session workdir)
          read-role-content   (readers/role-content-reader-for-mode mode session workdir)
          read-contents       #(if (:explicit-workdir? session)
                                 (readers/read-roles read-role-content parsing/worktree-roles)
                                 {})
          ;; Read before the session too: a role file it leaves unchanged
          ;; is an earlier session's, not this one's output. Only the role
          ;; files it wrote are parsed.
          pre-session         (read-contents)
          result              (body-fn session)
          refused?            (readers/allowlist-refused? result)
          collect?            (and (:explicit-workdir? session) (not refused?))
          written-roles       (if collect?
                                (readers/session-written-roles pre-session (read-contents))
                                #{})
          worktree-artifacts  (readers/read-roles read-role-artifact written-roles)
          {:keys [artifact context-misses context-reads codex-answers
                  codex-answer-log]} (when-not refused? (read-outputs-fn session))
          ;; A role file this session wrote that did not parse is dropped
          ;; from worktree-artifacts, and :warn/worktree-artifact-parse
          ;; already reports it. A file an earlier session left does not
          ;; count: this session delivered nothing.
          wrote-role-file?    (boolean (seq written-roles))]
      ;; Diagnostic INFO: MCP submission channel was skipped but the
      ;; worktree-promotion channel succeeded. Suppresses alarm for the normal
      ;; Write-based submission pattern while still being visible for diagnostics.
      (when (and (:explicit-workdir? session)
                 (nil? artifact)
                 (seq worktree-artifacts))
        (parsing/emit-system-message! :info/mcp-artifact-skipped
                              (or workdir "<no-workdir>")))
      ;; Hard-failure WARN: neither submission channel produced an artifact
      ;; and the session wrote no role file.
      (when (and collect?
                 (nil? artifact)
                 (empty? worktree-artifacts)
                 (not wrote-role-file?))
        (readers/emit-no-artifact-warning! session workdir))
      {:llm-result           result
       :artifact             artifact
       :worktree-artifacts   worktree-artifacts
       :context-misses       context-misses
       :context-reads        context-reads
       :codex-answers        codex-answers
       :codex-answer-log     codex-answer-log
       :pre-session-snapshot (:pre-session-snapshot session)
       :session-mode         mode})
    (finally
      (cleanup-fn session))))

;; Aliases: the moved definitions keep their artifact-session names for callers.
(def ^{:stratum 0} capsule-answers-present-marker
  "Alias of `parsing/capsule-answers-present-marker`."
  parsing/capsule-answers-present-marker)

(def ^{:stratum 0} capsule-output-boundary
  "Alias of `parsing/capsule-output-boundary`."
  parsing/capsule-output-boundary)

(defn ^{:stratum 0} linked-config?
  "True when an entry on the way from `config-root` (default: the
   process's working directory, as for the config files) down to the
   agent CLI config file `f` is a symbolic link (`readers/linked-entry`):
   a write, restore or delete of `f` would follow it out of the worktree."
  [config-root f]
  (some? (readers/linked-entry (or config-root (System/getProperty "user.dir")) f)))

(defn ^{:stratum 0} config-root-moved?
  "True when the session's config root no longer leads where it did when
   the session was created (`:config-root-id`): moved, replaced, or
   swapped for a link. `linked-config?` starts below the root, so it
   cannot see that; a root that was already a link then is recorded as
   one and is not moved. A session with no recorded identity counts as
   moved while its root can be read."
  [session]
  (not= (:config-root-id session) (readers/path-identity (:config-root session))))

(def ^{:stratum 0} allowlist-refused?
  "Alias of `readers/allowlist-refused?`."
  readers/allowlist-refused?)

(defn ^{:stratum 0} launch-dir
  "The directory an agent CLI started with LLM `opts` runs in: their
   `:workdir`, else the JVM's working directory."
  [opts]
  (or (:workdir opts) (System/getProperty "user.dir")))

(def ^{:stratum 0} ^:private cursor-refusal-messages
  {:capsule-unenforced :artifact-session/cursor-allowlist-capsule-unenforced
   :missing            :artifact-session/cursor-allowlist-missing
   :linked             :artifact-session/cursor-allowlist-linked
   :no-workdir         :artifact-session/cursor-allowlist-no-workdir
   :elsewhere          :artifact-session/cursor-allowlist-elsewhere
   :git-dirs           :artifact-session/cursor-allowlist-git-dirs})

(def ^{:stratum 0} cleanup-codex-mcp-config!
  "Alias of `cli-config/cleanup-codex-mcp-config!`."
  cli-config/cleanup-codex-mcp-config!)

(def ^{:stratum 0} cleanup-cursor-mcp-config!
  "Alias of `cli-config/cleanup-cursor-mcp-config!`."
  cli-config/cleanup-cursor-mcp-config!)

(def ^{:stratum 0} cleanup-cursor-permissions!
  "Alias of `cli-config/cleanup-cursor-permissions!`."
  cli-config/cleanup-cursor-permissions!)

(def ^{:stratum 0} hook-eval-command
  "Alias of `cli-config/hook-eval-command`."
  cli-config/hook-eval-command)

(def ^{:stratum 0} command-on-path?
  "Alias of `cli-config/command-on-path?`."
  cli-config/command-on-path?)

(def ^{:stratum 0} cursor-permission-allow
  "Alias of `cli-config/cursor-permission-allow`."
  cli-config/cursor-permission-allow)

(def ^{:stratum 0} cursor-permission-deny
  "Alias of `cli-config/cursor-permission-deny`."
  cli-config/cursor-permission-deny)

(def ^{:stratum 0} instant-str?
  "Alias of `parsing/instant-str?`."
  parsing/instant-str?)

(def ^{:stratum 0} key-ends-with?
  "Alias of `parsing/key-ends-with?`."
  parsing/key-ends-with?)

(def ^{:stratum 0} mcp-tools
  "Alias of `cli-config/mcp-tools`."
  cli-config/mcp-tools)

(def ^{:stratum 0} merge-answer-logs
  "Alias of `parsing/merge-answer-logs`."
  parsing/merge-answer-logs)

(def ^{:stratum 0} parse-uuid-strings
  "Alias of `parsing/parse-uuid-strings`."
  parsing/parse-uuid-strings)

(def ^{:stratum 0} read-artifact
  "Alias of `readers/read-artifact`."
  readers/read-artifact)

(def ^{:stratum 0} read-capsule-artifact
  "Alias of `readers/read-capsule-artifact`."
  readers/read-capsule-artifact)

(def ^{:stratum 0} read-capsule-codex-answers
  "Alias of `readers/read-capsule-codex-answers`."
  readers/read-capsule-codex-answers)

(def ^{:stratum 0} read-capsule-session-outputs
  "Alias of `readers/read-capsule-session-outputs`."
  readers/read-capsule-session-outputs)

(def ^{:stratum 0} read-capsule-worktree-artifact
  "Alias of `readers/read-capsule-worktree-artifact`."
  readers/read-capsule-worktree-artifact)

(def ^{:stratum 0} read-codex-answers
  "Alias of `readers/read-codex-answers`."
  readers/read-codex-answers)

(def ^{:stratum 0} read-context-misses
  "Alias of `readers/read-context-misses`."
  readers/read-context-misses)

(def ^{:stratum 0} read-context-reads
  "Alias of `readers/read-context-reads`."
  readers/read-context-reads)

(def ^{:stratum 0} read-worktree-artifact
  "Alias of `readers/read-worktree-artifact`."
  readers/read-worktree-artifact)

(def ^{:stratum 0} resolve-miniforge-command
  "Alias of `cli-config/resolve-miniforge-command`."
  cli-config/resolve-miniforge-command)

(def ^{:stratum 0} server-command
  "Alias of `cli-config/server-command`."
  cli-config/server-command)

(defn- ^{:stratum 0} codex-read-root
  "Where a host session's Codex context server reads: the explicit worktree,
   else the source root. A Codex role without a shell reads only through
   that server, so a server reading the source root would show a reviewer
   the code before the work in the worktree."
  [{:keys [explicit-workdir? workdir source-root]}]
  (if explicit-workdir? workdir source-root))

(def ^{:stratum 0} uuid-str?
  "Alias of `parsing/uuid-str?`."
  parsing/uuid-str?)

(def ^{:stratum 0} write-claude-settings!
  "Alias of `cli-config/write-claude-settings!`."
  cli-config/write-claude-settings!)

(def ^{:stratum 0} write-cursor-permissions!
  "Alias of `cli-config/write-cursor-permissions!`."
  cli-config/write-cursor-permissions!)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} governed-session-args
  "The `create-capsule-session!` arguments for a governed `context`: the
   executor, environment, capsule workdir and executor functions the
   workflow put in it (`:execution/execute-fn`,
   `:execution/write-session-files-fn`, `:execution/remove-session-files-fn`)."
  [context]
  [(:execution/executor context)
   (:execution/environment-id context)
   (or (:execution/capsule-workdir context) (:execution/worktree-path context) "/workspace")
   (or (:execution/execute-fn context) (missing-execute-fn!))
   {:write-session-files!  (:execution/write-session-files-fn context)
    :remove-session-files! (:execution/remove-session-files-fn context)}])

(defn ^{:stratum 1} write-capsule-mcp-config!
  "Write the MCP config and Claude settings as the capsule's session files
   (`:write-session-files!`): read-only to the agent and outside the
   checkout. The context server and the hook run `bb miniforge`
   (`context-server` is the CLI subcommand; `mcp-context-server` is only a
   bb task name). The server's artifact dir is the session's writable
   `:dir`. When there is no writer, the files cannot be written, or the
   writer put them in the checkout, the session is removed and gets a
   `:refusal` (`session-files-refusal`) in place of its config: the CLI
   must not run without them, nor with config the agent can change. A
   writer that throws removes the session and the exception propagates."
  [session]
  (let [write!     (:write-session-files! session)
        ;; Inside the capsule, bb and miniforge are available directly
        srv-cmd    {:command "bb" :args ["miniforge" "context-server" "--artifact-dir" (:dir session)]}
        mcp-config (json/generate-string
                    {"mcpServers" {"context" {"command" (:command srv-cmd)
                                              "args"    (:args srv-cmd)}}}
                    {:pretty true})
        hook-cmd   (hook-eval-command ["bb" "miniforge"] (:role session) (:workdir session))
        settings   (json/generate-string (cli-config/pre-tool-use-settings
                                          hook-cmd (cli-config/role-allowed-tools (:role session)))
                                         {:pretty true})
        ;; A writer that throws, not only one that fails, removes the session.
        written    (when write!
                     (try+ (write! (:executor session) (:environment-id session) (:session-id session)
                                   {"mcp-config.json" mcp-config "claude-settings.json" settings})
                           (catch Object _ (cleanup-capsule-session! session) (throw+))))
        config-dir (get-in written [:data :dir])
        ;; The checkout is agent-writable, so config there could be changed.
        reason     (cond
                     (not (and (:ok? written) config-dir)) (or (get-in written [:error :message]) (pr-str written))
                     (in-checkout? config-dir (:workdir session)) (msg/t :artifact-session/session-files-in-checkout {:dir config-dir}))
        refusal    (cond
                     (nil? write!) (session-files-refusal (msg/t :artifact-session/session-files-fn-missing)
                                                          {:missing :execution/write-session-files-fn})
                     reason        (session-files-refusal (msg/t :artifact-session/session-files-failed {:reason reason})
                                                          {:error (:error written)}))]
    (if refusal
      (do (cleanup-capsule-session! session) (assoc session :refusal refusal))
      (assoc session
             :config-dir config-dir
             :mcp-config-path (str config-dir "/mcp-config.json")
             :mcp-allowed-tools mcp-tools
             :supervision {:hook-eval-cmd hook-cmd
                           :settings-path (str config-dir "/claude-settings.json")
                           :opencode-permission (tool-supervisor/opencode-permission (:role session))
                           :codex (cli-config/codex-supervision (:role session) srv-cmd)
                           :policy :workspace-write}))))

(defn ^{:stratum 1} write-cursor-permissions-for-session!
  "Rewrite the session's .cursor/cli.json allowlist with a role's
   `disallowed-tools` applied (e.g. a reviewer that must not Write), the
   MCP denies of the session's `:role` (every MCP tool for a session with
   no role) and the managed denies (`write-cursor-permissions!`).

   No-op for capsule sessions — Cursor configs are host-only — and for a
   session with no config root, which would otherwise write into the JVM's
   working directory. Also no-op when git cannot say where the config
   root's git dir and common dir are (`cli-config/cursor-git-dir-deny`):
   a file that denies only `.git` would leave them writable. The rules
   are computed once and passed to the write, so the file holds the dirs
   git named for this check. Returns the path, or nil when skipped."
  [session disallowed-tools]
  (when-not (or (:capsule? session)
                (nil? (:config-root session))
                (linked-config? (:config-root session)
                                (cli-config/cursor-permissions-file (:config-root session))))
    (when-let [git-deny (cli-config/cursor-git-dir-deny (:config-root session))]
      (write-cursor-permissions! (:config-root session)
                                 (:role session)
                                 (:mcp-allowed-tools session)
                                 disallowed-tools
                                 git-deny))))

(defn ^{:stratum 1} write-mcp-config!
  "Write session config files for all supported CLI backends.

   Writes config files:
   - <session-dir>/mcp-config.json — MCP server config (for --mcp-config flag)
   - <session-dir>/claude-settings.json — Claude CLI hooks (passed via --settings)
   - .codex/config.toml — Codex MCP server config (cleaned up after session)
   - .cursor/mcp.json — Cursor MCP server config (cleaned up after session)
   - .cursor/cli.json — Cursor permission rules: the role's allows and its
     deny rules (cleaned up after session)

   Also populates :mcp-allowed-tools and :supervision on the session, and
   tracks the project-scoped files (.codex/config.toml, .cursor/mcp.json,
   .cursor/cli.json) in :mcp-cleanup-files for teardown. For each it
   keeps, in :mcp-config-restore, the bytes it had before (nil when
   absent) and the bytes it wrote, so teardown can restore them exactly;
   nothing is copied into the worktree for that. A project
   file with a link on its path (`linked-config?`) is not written: the
   agent CLI then runs without miniforge's entry in it.

   Arguments:
   - session - Session map from create-session!

   Returns: session (for threading)"
  [session]
  (let [srv-cmd       (server-command (:dir session) (:source-root session) (:workdir session))
        codex-cmd     (server-command (:dir session) (codex-read-root session) (:workdir session))
        config-root   (:config-root session)
        ;; A config file with a link on its path is not written, so that
        ;; neither the write nor the restore follows the link.
        [codex-file cursor-file perms-file]
        (map #(when-not (linked-config? config-root %) %)
             [(cli-config/codex-config-file config-root)
              (cli-config/cursor-mcp-file config-root)
              (cli-config/cursor-permissions-file config-root)])
        originals     (into {} (map (juxt str cli-config/file-bytes))
                            (remove nil? [codex-file cursor-file perms-file]))
        mcp-config    {"mcpServers" {"context" {"command" (:command srv-cmd)
                                                "args"    (:args srv-cmd)}}}
        _             (spit (:mcp-config-path session)
                            (json/generate-string mcp-config {:pretty true}))
        settings-path (write-claude-settings! (:dir session) (:role session) (:workdir session))
        codex-path    (when codex-file (cli-config/write-codex-mcp-config! config-root srv-cmd))
        cursor-path   (when cursor-file (cli-config/write-cursor-mcp-config! config-root srv-cmd))
        cursor-perms  (when perms-file (write-cursor-permissions! config-root (:role session) mcp-tools nil))
        hook-eval-cmd (hook-eval-command (resolve-miniforge-command) (:role session)
                                         (:workdir session))]
    (assoc session
           :mcp-allowed-tools mcp-tools
           :mcp-cleanup-files (filterv some? [codex-path cursor-path cursor-perms])
           :mcp-config-restore (into {} (for [[path original] originals]
                                          [path {:original original
                                                 :written (cli-config/file-bytes path)}]))
           :supervision {:hook-eval-cmd hook-eval-cmd
                         :settings-path settings-path
                         :opencode-permission (tool-supervisor/opencode-permission (:role session))
                         :codex (cli-config/codex-supervision (:role session) codex-cmd)
                         :policy :workspace-write
                         :task-context (:task-context session)
                         :phase (:phase session)})))

(defn ^{:stratum 1} cleanup-session!
  "Delete the temporary session directory and clean up injected configs.

   Puts .codex/config.toml and .cursor/mcp.json back byte for byte (or
   deletes them if miniforge created them) when they still hold what
   `write-mcp-config!` wrote; a tracked config reformatted here would be
   a change the implementer collects. If the agent changed one, removes
   only the [mcp_servers.artifact] block or the artifact entry
   (preserving the agent's change). Restores .cursor/cli.json to its
   exact pre-session bytes from :mcp-config-restore, whatever the session
   left there (or deletes it if miniforge created it).
   Unless the config root moved (below), then puts an explicit worktree's
   `.miniforge/<role>.edn` files back as they were before the session
   (`readers/restore-role-files!`), after `run-session` has read them,
   even when cleaning a config file throws.
   A role link that leads to a config file leaves that file as it was
   before the session too.
   A config file with a link on its path now (`linked-config?`) is left
   as it is: its restore, and the cleanup that would delete or rewrite
   it, would follow the link out of the worktree. The session directory,
   which holds them when there is no workdir, is deleted without
   following links (`fs/delete-tree`).
   When the config root itself was moved or swapped for a link since the
   session was created (`config-root-moved?`), no config file is touched,
   and a session directory that is that root is removed only when it is
   a link or empty, whether or not the session wrote any file: the
   message is printed on stderr and returned as a `:conflict` anomaly.
   Returns nil otherwise.

   Arguments:
   - session - Session map from create-session!"
  [session]
  (let [files  (:mcp-cleanup-files session)
        roles  (:pre-session-role-bytes session)
        moved? (and (or (seq files) roles) (config-root-moved? session))]
    ;; Clean up injected MCP entries from project-scoped config files
    (try+
     (doseq [path files
             :when (not (or moved? (linked-config? (:config-root session) path)))]
       (when-not (some->> (get (:mcp-config-restore session) path)
                          (cli-config/restore-config! path))
         (cond
           (str/ends-with? path "config.toml") (cleanup-codex-mcp-config! path)
           (str/ends-with? path "mcp.json") (cleanup-cursor-mcp-config! path)
           (str/ends-with? path "cli.json") (cleanup-cursor-permissions!
                                              path (get-in (:mcp-config-restore session) [path :original])))))
     ;; After the configs: a role link may lead to one, which the config
     ;; cleanup must see as the session left it. In `finally`, so a config
     ;; the cleanup cannot read leaves no session role file behind.
     (finally
       (when-not moved?
         (some->> roles (readers/restore-role-files! (:workdir session))))))
    ;; A moved root that is the session directory is no longer ours: a
    ;; link or an empty directory there is removed, any other is left.
    (try+
     (if (and (= (:dir session) (:config-root session)) (config-root-moved? session))
       (fs/delete-if-exists (:dir session))
       (fs/delete-tree (:dir session)))
     (catch Object _ nil))
    (when moved?
      (let [message (msg/t :artifact-session/config-root-moved {:root (:config-root session)})]
        (binding [*out* *err*] (println message))
        (anomaly/anomaly :conflict message {:config-root (:config-root session) :files files})))))

(defn ^{:stratum 1} validate-session
  "Validate a session map against the Session schema.

   Returns {:valid? true} or {:valid? false :errors ...}."
  [session]
  (if (m/validate Session session)
    {:valid? true}
    {:valid? false
     :errors (m/explain Session session)}))

(defn ^{:stratum 1} write-context-cache-for-session!
  "Write context cache to the appropriate location based on session type.
   Dispatches to capsule or host variant based on :capsule? flag. `evict`
   names paths whose bodies cached by earlier phases the server drops."
  ([session files] (write-context-cache-for-session! session files nil))
  ([session files evict]
   (if (:capsule? session)
     (write-capsule-context-cache! session files evict)
     (write-context-cache! session files evict))))

(defn ^{:stratum 1} create-capsule-session!
  "Create an artifact session inside a task capsule.
   Its writable directory (`:dir`, the context server's artifact dir) is
   made in the capsule's /tmp via the executor; `write-capsule-mcp-config!`
   writes its config as session files. Returns the session map with
   capsule paths and the executor functions.

   Three-arity form fails with a configuration error because agent must not
   reach upward into dag-executor. The workflow injects the executor's
   `execute-fn` and, in `session-fns`, its `:write-session-files!` and
   `:remove-session-files!`; without them the config write fails."
  ([executor env-id workdir]
   (create-capsule-session! executor env-id workdir (missing-execute-fn!)))
  ([executor env-id workdir execute-fn]
   (create-capsule-session! executor env-id workdir execute-fn {}))
  ([executor env-id workdir execute-fn {:keys [write-session-files! remove-session-files!]}]
   (let [exec!      execute-fn
         session-id (str (random-uuid))
         dir        (str capsule-artifact-dir-prefix session-id)
         _          (exec! executor env-id (str "mkdir -p " (file-artifacts/shell-quote dir)) {:workdir workdir})]
     {:dir                   dir
      :session-id            session-id
      :artifact-path         (str dir "/artifact.edn")
      :capsule?              true
      :explicit-workdir?     true
      :exec!                 exec!
      :write-session-files!  write-session-files!
      :remove-session-files! remove-session-files!
      :executor              executor
      :environment-id        env-id
      :workdir               workdir
      :pre-session-snapshot (try
                              (file-artifacts/snapshot-via-executor
                               exec! executor env-id workdir)
                              (catch Exception _
                                (file-artifacts/empty-snapshot)))})))

;; Stays here, calling the readers through the aliases above, so tests that
;; redefine artifact-session/read-artifact and friends still steer with-session.
(defn ^{:stratum 1} read-host-session-outputs
  "Read artifact + context-misses + context-reads from a host session's
   local directory. Host-mode counterpart of `read-capsule-session-outputs`
   — same return shape, plain filesystem reads instead of an executor
   round-trip."
  [session]
  (let [{:keys [answers answer-log]} (read-codex-answers session)]
    {:artifact         (read-artifact session)
     :context-misses   (read-context-misses session)
     :context-reads    (read-context-reads session)
     :codex-answers    answers
     :codex-answer-log answer-log}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} cursor-allowlist-refusal
  "Install the role's Cursor allowlist in a host `session`
   (`write-cursor-permissions-for-session!`, with the `:disallowed-tools` of
   the LLM `opts`) and return nil; or, when `llm-client` runs Cursor, a
   failed LLM response the caller returns instead of calling the LLM.
   Cursor runs with `--force` and reads `.cursor/cli.json` where it starts
   (`launch-dir`), so it is refused unless the session installed that file
   there: with no session or config root (a call outside an artifact
   session), when the file has a link on its path, when `opts` carry no
   `:workdir`, or when they start Cursor outside the session's config
   root, as with a session that has no explicit worktree, or when git
   cannot say where the config root's git dir and common dir are, so the
   file could not deny writes to them (`:git-dirs`). With no
   `:workdir` the CLI inherits the JVM's working directory, which the
   check cannot resolve by path: `user.dir` names where the JVM started,
   and that directory may have been moved and replaced since. In a capsule
   session it is always refused (`:capsule-unenforced`), before the host
   checks: no allowlist is written in the capsule."
  [session llm-client opts]
  (let [installed (write-cursor-permissions-for-session! session (:disallowed-tools opts))
        dir       (str (fs/canonicalize (launch-dir opts)))
        root      (some-> (:config-root session) fs/canonicalize str)
        reason    (cond
                    (not= :cursor (llm/client-backend llm-client)) nil
                    (:capsule? session) :capsule-unenforced
                    (nil? root)      :missing
                    (and (nil? installed)
                         (linked-config? (:config-root session)
                                         (cli-config/cursor-permissions-file (:config-root session)))) :linked
                    (nil? (:workdir opts)) :no-workdir
                    (not= dir root)  :elsewhere
                    (nil? installed) :git-dirs)]
    (when reason
      (let [path    (str (cli-config/cursor-permissions-file
                          (if (= :linked reason) (:config-root session) dir)))
            message (msg/t (cursor-refusal-messages reason) {:path path :root root :cwd dir})]
        {:success false
         :error   {:type "cursor-allowlist-refused" :message message}
         :anomaly (anomaly/anomaly (if (= :capsule-unenforced reason) :unsupported :conflict)
                                   message {:path path :reason reason})}))))

(defmacro ^{:stratum 2} with-artifact-session
  "Execute body with an artifact session, returning the artifact if found.

   Binds `session` in the body. After body completes, reads the artifact
   file and any context cache misses. Cleans up the temp directory regardless.

   DEPRECATED: prefer `with-session` for new call-sites. `with-session`
   supports both host and governed (capsule) modes, emits a WARN when
   neither MCP nor worktree artifacts are found, and correctly gates the
   worktree scan on an explicitly-provided worktree path. This macro
   bypasses that logic and does not emit WARN — retained only for existing
   call-sites that have not yet migrated.

   Usage:
     (with-artifact-session [session]
       (artifact-session/write-context-cache! session files-map nil)
       (call-llm ... {:mcp-config (:mcp-config-path session)}))"
  [[session-sym] & body]
  `(let [session# (-> (create-session!) write-mcp-config!)
         ~session-sym session#]
     (try
       (let [result# (do ~@body)]
         {:llm-result result#
          :artifact (read-artifact session#)
          :context-misses (read-context-misses session#)
          :pre-session-snapshot (:pre-session-snapshot session#)})
       (finally
         (cleanup-session! session#)))))

(defn ^{:stratum 2} with-readonly-session
  "Like `with-session`, but for READ-ONLY agents (e.g. the reviewer) that
   consume the MCP context cache but produce NO worktree artifact.

   Sets up the session + MCP config (host or governed/capsule, mirroring
   `with-session`), runs `body-fn`, and cleans up — but skips the artifact
   read + the nothing-found WARN that `run-session` does, since a reviewer
   has no work product to promote.

   A read-only session still produces one output: the §7.7.2 answer log
   (answers.edn), written by the MCP server when the agent records
   explicit peg answers. It is read BEFORE cleanup — previously the
   session directory was deleted with the log unread, so a reviewer's
   recorded answers never reached the durable consultation record.

   Returns {:llm-result <body-fn result>
            :codex-answers <vector-or-nil>
            :codex-answer-log :absent|:recorded|:unreadable}.

   Use when an agent needs cached reads (context_read/grep/glob) for
   exploration but does not write files. The hook's role comes from
   `context`, and a governed refusal is returned, as for `with-session`."
  [context body-fn]
  (let [run (fn [session read-answers-fn cleanup-fn]
              (try
                (let [result (body-fn session)
                      {:keys [answers answer-log]} (read-answers-fn session)]
                  {:llm-result       result
                   :codex-answers    answers
                   :codex-answer-log answer-log})
                (finally (cleanup-fn session))))]
    (if (governed? context)
      (let [session (-> (apply create-capsule-session! (governed-session-args context))
                        (assoc :role (:agent/role context))
                        write-capsule-mcp-config!)]
        (if (:refusal session)
          (select-keys (refused-session-result session) [:llm-result :codex-answers :codex-answer-log])
          (run session read-capsule-codex-answers cleanup-capsule-session!)))
      (let [workdir (:execution/worktree-path context)
            session (-> (if workdir
                          (create-session! {:workdir workdir
                                            :source-root (:source-root context)})
                          (create-session! {:source-root (:source-root context)}))
                        (assoc :role (:agent/role context))
                        write-mcp-config!)]
        (run session read-codex-answers cleanup-session!)))))

(defn ^{:stratum 2} with-session
  "Execute body-fn with the appropriate artifact session for the execution mode.

   In governed mode (context has :execution/executor, :execution/environment-id,
   and :execution/mode :governed), creates a capsule session inside the Docker
   container so the MCP server and hooks run inside the capsule boundary.
   Otherwise, creates a host session on the local filesystem.

   The session's PreToolUse hook enforces the tool policy
   (config/agent/tool-policy.edn) of the context's `:agent/role`, which
   `specialized/create-base-agent` sets on every call into an agent.
   Without one, the hook refuses every tool.

   Arguments:
   - context - Execution context map (from workflow runner)
   - body-fn - (fn [session] ...) that receives the session and returns LLM result

   Returns normalized map:
   {:llm-result :artifact :worktree-artifacts :context-misses :context-reads
    :codex-answers :codex-answer-log :pre-session-snapshot :session-mode}
   A governed session whose session files were not written returns its
   refusal as `:llm-result` without calling `body-fn` or reading anything."
  [context body-fn]
    (if (governed? context)
      (let [session (-> (apply create-capsule-session! (governed-session-args context))
                        (assoc :role (:agent/role context))
                        write-capsule-mcp-config!)]
        (if (:refusal session)
          (refused-session-result session)
          (run-session session body-fn read-capsule-session-outputs cleanup-capsule-session! :capsule)))
    (let [workdir (:execution/worktree-path context)
          session (-> (if workdir
                        (create-session! {:workdir workdir
                                          :source-root (:source-root context)})
                        (create-session! {:source-root (:source-root context)}))
                      (assoc :role (:agent/role context))
                      write-mcp-config!)]
      (run-session session body-fn read-host-session-outputs cleanup-session! :host))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create a session
  (def s (-> (create-session!) write-mcp-config!))
  s
  ;; => {:dir "/tmp/miniforge-artifact-xxx"
  ;;     :mcp-config-path "/tmp/miniforge-artifact-xxx/mcp-config.json"
  ;;     :artifact-path "/tmp/miniforge-artifact-xxx/artifact.edn"}

  ;; Check config was written
  (slurp (:mcp-config-path s))

  ;; Read artifact (returns nil if not written yet)
  (read-artifact s)

  ;; Cleanup
  (cleanup-session! s)

  :leave-this-here)
