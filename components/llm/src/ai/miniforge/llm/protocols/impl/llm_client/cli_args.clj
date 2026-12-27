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
(ns ai.miniforge.llm.protocols.impl.llm-client.cli-args
  "Argument builders for the agent CLI backends (Claude, Codex, Cursor,
   OpenCode, echo)."
  (:require
   [clojure.string :as str]
   [cheshire.core :as json]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]
   [ai.miniforge.response.interface :as response]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Backend configurations
;; Named argument builders — extracted from the backends config map for clarity.
(defn ^{:stratum 0} claude-mcp-allowlist-string
  "Claude CLI's --allowedTools wire format.

   Accepts two entry shapes:
   - `{:mcp/server :mcp/tool}` keyword map → `mcp__<server>__<tool>`
     (MCP tool; server name comes from the mcp-config.json key)
   - Keyword by itself → `(name kw)` (native Claude Code tool,
     e.g. `:Write`)

   Entries are joined with commas. A malformed entry throws via
   `(name nil)` at the call site."
  [mcp-allowed-tools]
  (->> mcp-allowed-tools
       (mapv (fn [t]
               (if (keyword? t)
                 (name t)
                 (let [{:mcp/keys [server tool]} t]
                   (str "mcp__" (name server) "__" (name tool))))))
       (str/join ",")))

(def ^{:stratum 0} ^:private claude-isolation-args
  "Flags that keep a call off the operator's Claude Code setup: no
   built-in tools, no user/project/local settings (so no hooks and no
   plugins), and no skills or slash commands. Without them a single-turn
   completion loads the operator's hooks and plugins: a SessionStart hook
   that tells the model to load a skill ends a one-turn call on a tool
   call with no answer, and the setup adds ~36K tokens of context to every
   call. Paired with --strict-mcp-config, added in `claude-args` when no
   --mcp-config is given."
  ["--tools" "" "--setting-sources" "" "--disable-slash-commands"])

(def ^{:stratum 0} ^:private claude-session-args
  "Flags for a call inside an artifact session, which runs miniforge's
   PreToolUse hook: load none of the operator's user, project or local
   settings (the session's own --settings file still applies), and refuse
   any tool the hook does not explicitly allow. The tool policy then
   decides alone; the operator's permission mode, allow rules, hooks and
   plugins do not reach the session."
  ["--setting-sources" "" "--permission-mode" "dontAsk"])

(def ^{:stratum 0} ^:private claude-input-format-flag
  "Claude CLI flag that selects how the user prompt is delivered. Paired
   with `claude-input-format-stdin` (the only value we use today), this
   tells the CLI to read the prompt from stdin instead of argv."
  "--input-format")

(def ^{:stratum 0} ^:private claude-input-format-stdin
  "Argument value for `claude-input-format-flag` that switches the CLI
   to text-on-stdin input mode."
  "text")

(def ^{:stratum 0} ^:private codex-ability-off
  "The `codex exec` arguments that take an ability away from a session, by
   ability. Writing has none: it is the sandbox mode (`codex-grant-args`).
   Image generation is a feature of its own, on by default and left on when
   viewing images is off. Its tool sends the image files the model names to
   the provider, and writes the images it makes to disk. Apps, also on by
   default, add a hosted MCP server whose tools reach the apps connected to
   a ChatGPT sign-in."
  (array-map :shell            ["--disable" "shell_tool"]
             :image            ["--disable" "view_image"]
             :image-generation ["--disable" "image_generation"]
             :apps             ["--disable" "apps"]
             :web              ["-c" "web_search=\"disabled\""]
             :sub-agents       ["-c" "agents.enabled=false"]))

(defn- ^{:stratum 0} codex-context-server-args
  "The `-c` overrides that give a Codex session miniforge's context server
   (`:command`, `:args`, `:env-vars`), offering only `tools`, each call
   approved. `required` ends the session at its start when the server
   cannot run, so no session goes on without its context tools. A JSON
   string or array is also the TOML that `-c` reads."
  [{:keys [command args env-vars]} tools]
  (mapcat (fn [[setting value]]
            ["-c" (str "mcp_servers.context." setting "=" (json/generate-string value))])
          [["command" command]
           ["args" args]
           ["env_vars" env-vars]
           ["enabled_tools" tools]
           ["default_tools_approval_mode" "approve"]
           ["required" true]]))

(defn ^{:stratum 0} cursor-args
  "Build CLI arguments for the Cursor backend (binary `agent`).

   Flags follow https://cursor.com/docs/cli/reference/parameters:

     -p / --print  non-interactive run with tool access
     --force       the CLI approves every tool call that no `deny` rule
                   blocks, shell commands, MCP calls, web search and
                   fetch included, and skips its own protected-path
                   checks (read from the installed CLI bundle,
                   2026.01.23-916f423; not run live)

   Tool restriction is enforced out-of-band by the `deny` rules in the
   .cursor/cli.json the agent session writes (see
   artifact-session/write-cursor-permissions!), not via CLI flags. Under
   --force the file's `allow` list narrows nothing. We do not pass
   --approve-mcps (which would blanket-approve every MCP server). Without
   it the bundle skips an MCP server its approvals file does not list, so
   the session's MCP server likely never loads (inferred, not run live).
   Cursor exposes no system-prompt flag, so `system` is prepended to the
   user prompt."
  [{:keys [prompt system model]}]
  (let [prompt (if system (str system "\n\n" prompt) prompt)]
    (cond-> ["-p" "--force"]
      model (into ["--model" model])
      true  (conj prompt))))

(def ^{:stratum 0} ^:private policy-agent
  "The OpenCode agent every call selects. Its permissions come from the
   call's inline config (`opencode-env`), and OpenCode applies an agent's
   rules after the global ones, so the agent's own rules win over any
   allow the operator's global config holds. The worktree's project config
   is not read at all. The name is random per process."
  (delay (str "miniforge-" (subs (str (java.util.UUID/randomUUID)) 0 8))))

(defn ^{:stratum 0} operator-opencode-config
  "The OPENCODE_CONFIG_CONTENT the operator set, parsed, so an isolated
   call keeps its provider, model and endpoint settings; {} when unset.
   Throws an :anomalies/incorrect anomaly when it is set but is not a
   plain JSON object: OpenCode also reads JSONC, which miniforge cannot
   rewrite without dropping the operator's settings."
  []
  (let [raw (settings/getenv-value "OPENCODE_CONFIG_CONTENT")]
    (if (str/blank? raw)
      {}
      (let [parsed (try+ (json/parse-string raw) (catch Object _ nil))]
        (if (map? parsed)
          parsed
          (response/throw-anomaly! :anomalies/incorrect
                                   "OPENCODE_CONFIG_CONTENT must be a plain JSON object for miniforge to set an OpenCode call's permissions"
                                   {}))))))

(defn ^{:stratum 0} opencode-permission
  "The OpenCode permission block for a call: the role's block a session
   call carries as `:opencode-permission` under `:supervision`, and every
   permission denied (`[:opencode :deny-all-permission]` in
   llm/client-defaults.edn) for anything else: a call outside an artifact
   session, one that asks to be `:isolated?`, and a session call that
   carries no block."
  [{:keys [supervision isolated?]}]
  (let [deny (settings/client-default [:opencode :deny-all-permission])]
    (if isolated? deny (get supervision :opencode-permission deny))))

(defn ^{:stratum 0} external-directory-rule
  "OpenCode's external_directory permission for a call: every path
   outside the worktree denied, and OpenCode's own tool-output directory
   (where it keeps every session's full tool output) denied by its exact
   glob. OpenCode's agent resolver appends an allow for that glob unless
   the same glob is denied, so a plain \"deny\" would leave it open. The
   glob is joined as OpenCode's path.join does: separators collapsed, and
   the wildcard after the platform's own `separator` (a backslash on
   Windows), since the resolver compares the glob as text."
  [& [separator]]
  (let [data (or (not-empty (settings/getenv-value "XDG_DATA_HOME"))
                 (str (settings/getenv-value "HOME") "/.local/share"))
        dir  (java.nio.file.Paths/get (str data) (into-array String ["opencode" "tool-output"]))]
    (array-map "*" "deny" (str (.normalize dir) (or separator java.io.File/separator) "*") "deny")))

(defn ^{:stratum 0} echo-args
  "Build CLI arguments for the echo (test) backend."
  [{:keys [prompt]}]
  [prompt])

(defn- ^{:stratum 0} default-claude-cli-budget-usd
  []
  (settings/client-default [:claude-cli :default-budget-usd]))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} codex-abilities
  "Everything a Codex call can be granted."
  (into #{:write} (keys codex-ability-off)))

(defn- ^{:stratum 1} codex-grant-args
  "The arguments that hold a Codex call to what it was granted: the
   `:codex` grants an artifact session puts under `:supervision`
   (`:abilities`, `:context-server`, `:context-tools`). The sandbox is
   `workspace-write` only with the `:write` ability, else `read-only`; an
   MCP server runs outside the sandbox, so the context server still writes
   its own session files. A call outside an artifact session, or one that
   asks to be `:isolated?`, was granted nothing: it answers from its
   prompt, as on the other backends."
  [{:keys [supervision isolated?]}]
  (let [{:keys [abilities context-server context-tools]} (when-not isolated? (:codex supervision))]
    (concat [(if (contains? abilities :write) "--sandbox=workspace-write" "--sandbox=read-only")]
            (mapcat val (apply dissoc codex-ability-off abilities))
            (when context-server (codex-context-server-args context-server context-tools)))))

(defn ^{:stratum 1} opencode-args
  "Build CLI arguments for the OpenCode backend.

   OpenCode owns provider credentials, model aliases, and MCP config.
   Miniforge passes the selected model through and treats OpenCode as the
   common provider wrapper instead of handling API keys directly.

   Every call runs `--pure` (no external plugins) as `policy-agent`, whose
   permissions `opencode-env` sets (`opencode-permission`). A call may not
   `:attach` to a running server (its own config decides its tools), run a
   configured `:command` (one can expand shell expressions and name its own
   agent), or resume a session with `:session`, `:continue?` or `:fork?` (a
   session's saved permission rules apply after the agent's)."
  [{:keys [prompt model files format prompt-via] :as request}]
  (when-let [refused (seq (filter #(get request %) [:attach :command :session :continue? :fork?]))]
    (response/throw-anomaly! :anomalies/incorrect
                             "An OpenCode call cannot attach, run a configured command, or resume a session"
                             {:refused (vec refused)}))
  (cond-> ["run" "--pure" "--agent" @policy-agent]
    model       (into ["--model" model])
    (seq files) (into (mapcat (fn [file] ["--file" file]) files))
    format      (into ["--format" format])
    (= :argv prompt-via) (conj prompt)))

(defn ^{:stratum 1} opencode-env
  "Environment entries for an OpenCode call: OPENCODE_PURE=1,
   OPENCODE_DISABLE_PROJECT_CONFIG=1, and OPENCODE_CONFIG_CONTENT, the
   operator's own inline config (`operator-opencode-config`) with the
   call's permissions (`opencode-permission`) set globally and on
   `policy-agent`, which the call selects, with external_directory set by
   `external-directory-rule`. Key order is kept, since OpenCode applies
   the last rule that matches. Project config is off
   because the worktree is content an agent can write: an opencode.json or
   .opencode/agent/<name>.md there would merge into the agent once its
   name is known (it shows in the process list), and a project MCP server
   would start even under --pure."
  [request]
  (let [permission (assoc (opencode-permission request) "external_directory" (external-directory-rule))
        agent      {"mode" "primary"
                    "description" "miniforge: the tools this call may use"
                    "permission" permission}]
    {"OPENCODE_PURE" "1"
     "OPENCODE_DISABLE_PROJECT_CONFIG" "1"
     "OPENCODE_CONFIG_CONTENT"
     (json/generate-string
      (-> (operator-opencode-config)
          (assoc "permission" permission)
          (update "agent" #(assoc (if (map? %) % {}) @policy-agent agent))))}))

(defn ^{:stratum 1} claude-args
  "Build CLI arguments for the Claude backend.

   Prompt delivery is controlled by `:prompt-via` on the request map:

     :argv  (default) — prompt is conjoined as a positional argv arg.
                        Legacy behavior; kept for tests + backends that
                        do not invoke the planner-sized prompt path.
     :stdin           — prompt is omitted from argv; `--input-format text`
                        tells claude to read the user prompt from stdin.
                        Required for the planner / implementer path
                        because system-prompt + spec text +
                        existing-files context regularly exceeds POSIX
                        ARG_MAX once combined into argv (observed
                        2026-05-07 stage-3 dogfood: \"Argument list too
                        long\" on plan phase).

   Callers (handle-streaming / complete-impl) read `:prompt-via` from
   the backend config and thread it into the request map before
   invoking this fn; for :stdin they additionally pipe the prompt
   string into the process via the exec layer's `:stdin` option.

   A `:streaming?` call writes stream-json events (which need
   `--verbose`). Any other call writes the run's result object
   (`--output-format json`), one JSON line that `complete-impl` reads
   through the stream parser (`:buffered-output :jsonl`): plain text output
   carries no stop reason, so a run cut at `--max-turns` would read as an
   ordinary CLI error.

   The system prompt goes as `--system-prompt-file` when the request
   carries `:system-prompt-file` (`system-prompt/call-with-system-prompt`
   writes it), else as `--system-prompt`.

   A call runs isolated (`claude-isolation-args`) when the request sets
   `:isolated?` or carries no hook settings (no `:settings-path` under
   `:supervision`). Only an artifact session writes those settings, so a
   call outside one has no PreToolUse hook: it gets no built-in tools and
   none of the operator's settings, hooks, plugins or skills, rather than
   whatever tools the operator's own settings would allow it. A call
   with hook settings and no `:isolated?` gets `claude-session-args`
   instead; when it also names `:tools`, it gets only those built-in
   tools.

   A request with `:effort` (`:low`, `:medium`, `:high`, ...) sets
   `--effort`, which bounds how long the model thinks before it answers.
   Without it the CLI's default applies, and a model can spend its whole
   output budget thinking: on a policy-judge prompt `claude-sonnet-4-6`
   wrote no answer in 22 minutes (dogfood run 5, 2026-12-11)."
  [{:keys [prompt system system-prompt-file max-tokens streaming? mcp-config
           mcp-allowed-tools disallowed-tools supervision budget-usd max-turns
           model effort resume prompt-via isolated? tools]
    :or   {prompt-via :argv}}]
  (let [budget (or budget-usd
                   (when max-tokens (default-claude-cli-budget-usd)))
        stdin? (= prompt-via :stdin)
        isolate? (or isolated? (not (:settings-path supervision)))]
    (cond-> ["-p" "--output-format" (if streaming? "stream-json" "json")]
      streaming?                   (conj "--verbose")
      stdin?                       (conj claude-input-format-flag
                                         claude-input-format-stdin)
      ;; --strict-mcp-config: only load the MCP servers from our
      ;; --mcp-config, ignoring the host's user/project MCP config. On
      ;; the local worktree executor the agent CLI otherwise inherits the
      ;; operator's personal ~/.claude MCP servers (e.g. Gmail / Calendar
      ;; / Drive), whose tool schemas bloat the agent's fixed context
      ;; overhead. On 2026-06-07 that leakage pushed the planner's
      ;; first-turn prompt past the 200k window — a single ToolSearch
      ;; result tipped it over and the CLI returned "Prompt is too long"
      ;; (plan phase, review-redirect-convergence dogfood adhoc-2135293220).
      ;; The container executor is already isolated from host config; this
      ;; brings the local runner to parity for the MCP vector. Mirrors the
      ;; codex builder's --ignore-user-config.
      mcp-config                   (into ["--mcp-config" mcp-config
                                          "--strict-mcp-config"])
      isolate?                     (into claude-isolation-args)
      (and isolate? (not mcp-config)) (conj "--strict-mcp-config")
      (not isolate?)               (into claude-session-args)
      ;; Allow rules pre-approve; they do not restrict, and dontAsk still
      ;; runs a built-in tool that needs no approval. A session that names
      ;; its tools gets only those.
      (and (not isolate?) (some? tools)) (into ["--tools" (str/join "," tools)])
      ;; A session call's allow rules come from its settings file alone
      ;; (the role's tools); the shared list here would grant every role
      ;; context_write and context_edit if the hook ever let a call fall through.
      (and isolate? (seq mcp-allowed-tools))
      (into ["--allowedTools" (claude-mcp-allowlist-string mcp-allowed-tools)])
      (seq disallowed-tools)       (into ["--disallowedTools" (str/join "," disallowed-tools)])
      (:settings-path supervision) (into ["--settings" (:settings-path supervision)])
      system-prompt-file           (into ["--system-prompt-file" system-prompt-file])
      (and system (not system-prompt-file)) (into ["--system-prompt" system])
      budget                       (into ["--max-budget-usd" (str budget)])
      max-turns                    (into ["--max-turns" (str max-turns)])
      model                        (into ["--model" model])
      effort                       (into ["--effort" (name effort)])
      resume                       (into ["--resume" resume])
      (not stdin?)                 (conj prompt))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} codex-args
  "Build CLI arguments for the Codex backend.

   Approvals stay off, and the call gets only what its role was granted
   (`codex-grant-args`). A request with `:network-access? true`, which only
   a client created with it sets (see `completion/with-client-config`),
   also gets `-c sandbox_workspace_write.network_access=true`: commands the
   agent runs inside a `workspace-write` sandbox may then reach the
   network. Without it Codex's default applies, and those commands have no
   network.

   A request with `:effort` (`:low`, `:medium`, `:high`, ...) sets
   `-c model_reasoning_effort=<level>`, which bounds how long the model
   reasons before it answers.

   The system prompt goes in `developer_instructions`, which Codex sends
   as a developer message after its own instructions. Codex exits at once
   on a `-c` setting it does not know."
  [{:keys [prompt model system prompt-via network-access? effort]
    :or {prompt-via :stdin} :as request}]
  (let [stdin? (= prompt-via :stdin)]
    (cond-> ["exec"
             "--json"
             "--ignore-user-config"
             "--skip-git-repo-check"
             "-c" "approval_policy=never"]
      true   (into (codex-grant-args request))
      (true? network-access?) (into ["-c" "sandbox_workspace_write.network_access=true"])
      model  (into ["-m" model])
      effort (into ["-c" (str "model_reasoning_effort=" (name effort))])
      system (into ["-c" (str "developer_instructions=" (json/generate-string system))])
      stdin? (conj "-")
      (not stdin?) (conj prompt))))
