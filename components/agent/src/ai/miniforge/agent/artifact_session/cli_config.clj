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
(ns ai.miniforge.agent.artifact-session.cli-config
  "Agent CLI config an artifact session writes: the miniforge and MCP
   server commands, the Claude PreToolUse hook settings, the Codex MCP
   block, and the Cursor MCP config and permission allowlist, with their
   cleanup. Every file written in the worktree goes to a temp file moved
   over it (`readers/replace-file!`): a hard link there to a file outside
   is replaced, never written through."
  (:require
   [ai.miniforge.agent.artifact-session.readers :as readers]
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [ai.miniforge.agent.tool-policy :as tool-policy]
   [ai.miniforge.agent.tool-supervisor :as tool-supervisor]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} command-on-path?
  "Check if a command exists on PATH. `fs/which` resolves it on every OS
   (with PATHEXT on Windows, which has no `which` binary)."
  [cmd]
  (boolean (some-> cmd fs/which)))

(defn- ^{:stratum 0} find-bb-root
  "Find the nearest ancestor directory whose bb.edn is miniforge's own: its
   :tasks define the `miniforge` and `mcp-context-server` tasks that the
   MCP server and PreToolUse hook commands run.

   Any other bb.edn (a user repository's own, or one that does not parse)
   is skipped. Taking it would point both commands at tasks that do not
   exist there: the MCP server would not start, and the PreToolUse hook
   would fail and so block every tool (`hook-eval-command`)."
  []
  (loop [dir (.getCanonicalFile (io/file (System/getProperty "user.dir")))]
    (let [bb-file (io/file dir "bb.edn")
          tasks   (when (.isFile bb-file)
                    (try+
                     (:tasks (edn/read-string {:default tagged-literal}
                                              (slurp bb-file)))
                     (catch Exception _ nil)))]
      (cond
        (and (map? tasks)
             (contains? tasks 'miniforge)
             (contains? tasks 'mcp-context-server))
        (.getPath dir)

        (nil? (.getParentFile dir)) nil
        :else (recur (.getParentFile dir))))))

(def ^{:stratum 0} ^:private codex-artifact-table-pattern
  #"^\[mcp_servers\.artifact(?:\..+)?\]\s*$")

(def ^{:stratum 0} ^:private toml-table-pattern
  #"^\[[^]]+\]\s*$")

(def ^{:stratum 0} ^:private cursor-mcp-unparseable-backup-suffix
  "Suffix of the copy kept of a .cursor/mcp.json that is not a JSON object,
   so replacing it never destroys the user's only copy."
  ".unparseable.bak")

(defn ^{:stratum 0} codex-config-file
  "The Codex project config under `config-root` (default: the process's
   working directory)."
  [config-root]
  (io/file (or config-root (System/getProperty "user.dir")) ".codex" "config.toml"))

(defn ^{:stratum 0} cursor-mcp-file
  "The Cursor MCP config under `config-root` (default: the process's
   working directory)."
  [config-root]
  (io/file (or config-root (System/getProperty "user.dir")) ".cursor" "mcp.json"))

(defn ^{:stratum 0} cursor-permissions-file
  "The Cursor permission allowlist under `config-root` (default: the
   process's working directory)."
  [config-root]
  (io/file (or config-root (System/getProperty "user.dir")) ".cursor" "cli.json"))

(defn ^{:stratum 0} file-bytes
  "The bytes of the file at `path`, or nil when there is no such file."
  [path]
  (when (fs/regular-file? path)
    (fs/read-all-bytes path)))

(defn ^{:stratum 0} cleanup-cursor-permissions!
  "Put .cursor/cli.json at `path` back as it was before the session,
   whatever the session left in it: its pre-session bytes `original`,
   kept in memory (`:mcp-config-restore`), written to a temp file moved
   over `path` (`readers/replace-file!`), or no file when `original` is
   nil. User and project rules come back byte for byte, even where they
   overlap a managed rule. The caller first checks the path for a link
   (`artifact-session/linked-config?`); the move replaces a link and never
   writes through it."
  [path original]
  (try+
   (if original
     (readers/replace-file! path original)
     (fs/delete-if-exists path))
   (catch Exception _ nil)))

(defn- ^{:stratum 0} read-cursor-mcp-config
  "Parse an existing .cursor/mcp.json. Returns the JSON object map, {} for
   a blank file, or nil when the content is not a JSON object (unparseable
   or another JSON type)."
  [^java.io.File config-file]
  (let [text   (slurp config-file)
        ;; `parse-string` stops after the first value and ignores what follows,
        ;; so a file like `{} {"keep": 1}` would read as `{}`. `parsed-seq`
        ;; yields every top-level value; exactly one object is the only
        ;; content safe to merge into.
        values (try+
                (doall (json/parsed-seq (java.io.StringReader. text)))
                (catch Exception _ nil))]
    (cond
      (str/blank? text)                         {}
      (and (= 1 (count values)) (map? (first values))) (first values))))

(defn- ^{:stratum 0} mcp-tool->cursor-permission
  "Translate one agent-agnostic `mcp-tools` entry into a Cursor permission
   rule string (https://cursor.com/docs/cli/reference/permissions).

     {:mcp/server S :mcp/tool T} -> \"Mcp(artifact:T)\"  (artifact is the key
                                                    `write-cursor-mcp-config!`
                                                    gives miniforge's server
                                                    in .cursor/mcp.json, which
                                                    Cursor matches; S is its
                                                    key in Claude's config)
     :Write / :Edit / :MultiEdit -> \"Write(**)\"  (Cursor models all edits
                                                    as writes; no Edit primitive)
     :Bash                       -> \"Shell(*)\"
     :Read                       -> \"Read(**)\"

   Returns nil for entries with no Cursor analog, such as :Grep, :Glob,
   :LS, :WebSearch and :WebFetch."
  [tool]
  (cond
    (map? tool)
    (format "Mcp(artifact:%s)" (name (:mcp/tool tool)))

    (#{:Write :Edit :MultiEdit} tool)
    "Write(**)"

    (= :Bash tool) "Shell(*)"
    (= :Read tool) "Read(**)"

    :else nil))

(def ^{:stratum 0} cursor-permission-deny
  "Hard denials applied regardless of the allowlist. Deny takes precedence
   over allow in Cursor, so these block secret writes even when Write(**) is
   allowed. Globs follow Cursor's documented Write(pathOrGlob) form."
  ["Write(**/.env*)" "Write(**/*.key)" "Write(**/*.pem)"])

(defn ^{:stratum 0} cursor-protected-path-deny
  "Cursor `deny` rules for git metadata and the agent and session config
   paths miniforge manages (`managed-config-paths`, the tool policy's
   :tool/managed-config-paths): `Write(**/P)` and `Write(**/P/**)` for
   `.git` and for each path that no other listed path lies under. A
   directory the policy lists only so the Claude hook follows a link on
   it, like `.cursor`, adds no rule. Cursor matches a rule against the
   absolute path, so each glob starts with `**/`. It matches letter case
   exactly, and its globs have no character classes (the bundle's
   `matchGlob` escapes every regex character but `*`), so each path also
   gets the spellings with each component capitalized or upper-cased
   (`.Git`, `.GIT`, `.Cursor/CLI.JSON`), which name the same file on a
   case-insensitive volume. A mixed spelling such as `.gIt` still passes.
   Links: `cursor-linked-path-deny`."
  [managed-config-paths]
  (let [leaf?    (fn [p] (not-any? #(str/starts-with? % (str p "/")) managed-config-paths))
        spell    (fn [part] (distinct [part (str/replace-first part #"[a-z]" str/upper-case) (str/upper-case part)]))
        variants (fn [p] (let [[head & more] (str/split p #"/")]
                           (reduce (fn [acc part] (for [a acc s (spell part)] (str a "/" s))) (spell head) more)))]
    (->> (cons ".git" (filter leaf? managed-config-paths))
         (mapcat variants)
         (mapcat (fn [p] [(str "Write(**/" p ")") (str "Write(**/" p "/**)")]))
         distinct
         vec)))

(defn ^{:stratum 0} cursor-linked-path-deny
  "Cursor `deny` rules for where links under `root` lead from the paths
   `cursor-protected-path-deny` covers, and from each direct entry of those
   that are directories (`tool-policy/with-children`, which the Claude
   hook applies to the managed paths). Cursor matches a rule against the
   path written, with no link followed, so a write to a link's target by
   the target's own name passes the `**/P` rules. For each such path whose
   resolved form (`tool-policy/follow-links`) is not the path itself:
   `Write(T)` and `Write(T/**)` for that form and for its canonical form,
   or that form alone when a link loop leaves no canonical form. `root`
   is made absolute and normalized first, so a `..` in a link target
   climbs from where the root is; a `..` written in the root itself is
   removed by text, which differs from the kernel only after a link in
   the root. Cursor trims a rule's path, so a target that ends in
   whitespace gets `Write(T*)`, which keeps the whitespace and also
   matches longer names that start with it. Only links on disk now
   count: a link made after this file is written, or a hard link, gets
   no rule."
  [root managed-config-paths]
  (let [root    (-> root fs/absolutize fs/normalize str)
        leaf?   (fn [p] (not-any? #(str/starts-with? % (str p "/")) managed-config-paths))
        lexical (fn [p] (.normalize (.toPath (io/file root p))))
        targets (fn [p] (let [^java.nio.file.Path t (.normalize ^java.nio.file.Path (tool-policy/follow-links root p))]
                          (when (not= (lexical p) t)
                            (distinct [(str t) (try+ (str (.getCanonicalFile (.toFile t)))
                                                     (catch java.io.IOException _ (str t)))]))))
        rules   (fn [t] [(str "Write(" t (when (re-find #"(?U)[\s\x{FEFF}]$" t) "*") ")")
                         (str "Write(" t "/**)")])]
    (->> (tool-policy/with-children root (cons ".git" (filter leaf? managed-config-paths)))
         (mapcat targets)
         (mapcat rules)
         distinct
         vec)))

(defn ^{:stratum 0} git-metadata-dirs
  "The git dir and common dir of the repository `root` is in, as git run
   in `root` prints them: `[git-dir common-dir]`, the first absolute, the
   second absolute or relative to `root`. Nil when git cannot answer: not
   a repository, git missing, or any other failure, and when the first is
   not absolute: a git that does not know `--absolute-git-dir` prints it
   back and exits 0. A `.git` file
   (`gitdir: <path>`, as in a linked worktree or a submodule), a linked
   worktree's `commondir` and the environment all move them, so git is
   asked and no file is parsed here, as in pr-lifecycle's
   `policy-eval.git-dir/metadata`. Git runs with hooks off and with `env`
   (a map) less the variables that bind git to one repository, so a
   GIT_DIR this process inherited (a git hook exports one) does not answer
   for another repository. Those are release-executor's
   `repository-env-vars`: what `git rev-parse --local-env-vars` prints,
   and GIT_INTERNAL_SUPER_PREFIX of git 2.11 through 2.39. A copy, as a
   local, because release-executor depends on this component through
   workflow."
  [root env]
  (try+
   (let [repository-env-vars ["GIT_ALTERNATE_OBJECT_DIRECTORIES" "GIT_CONFIG" "GIT_CONFIG_PARAMETERS"
                              "GIT_CONFIG_COUNT" "GIT_OBJECT_DIRECTORY" "GIT_DIR" "GIT_WORK_TREE"
                              "GIT_IMPLICIT_WORK_TREE" "GIT_GRAFT_FILE" "GIT_INDEX_FILE"
                              "GIT_NO_REPLACE_OBJECTS" "GIT_REPLACE_REF_BASE" "GIT_PREFIX"
                              "GIT_SHALLOW_FILE" "GIT_COMMON_DIR" "GIT_INTERNAL_SUPER_PREFIX"]
         {:keys [exit out]} (shell/sh "git" "-c" "core.hooksPath=/dev/null" "rev-parse"
                                      "--absolute-git-dir" "--git-common-dir"
                                      :dir (str root)
                                      :env (apply dissoc (into {} env) repository-env-vars))
         ;; One path per line, spaces kept: git treats them as part of the name.
         dirs (str/split-lines (str out))]
     (when (and (zero? exit) (= 2 (count dirs)) (.isAbsolute (io/file ^String (first dirs))))
       dirs))
   (catch Exception _ nil)))

(defn- ^{:stratum 0} write-deny-rules
  "`Write(T)` and `Write(T/**)` for path `T`, with `Write(T*)` when `T`
   ends in whitespace, which Cursor trims (as `cursor-linked-path-deny`
   writes its rules)."
  [t]
  [(str "Write(" t (when (re-find #"(?U)[\s\x{FEFF}]$" t) "*") ")")
   (str "Write(" t "/**)")])

(def ^{:stratum 0} ^:private cursor-write-tools
  "Native tools that Cursor collapses into the single Write(**) permission.
   Cursor cannot express a partial write restriction, so disallowing any one
   of these drops the whole write permission."
  #{:Write :Edit :MultiEdit})

(def ^{:stratum 0} mcp-tools
  "Tools the inner agent is auto-approved to call, as generic data.

   Each backend adapter (claude, codex, cursor-agent, …) translates
   this into the allowlist / approval shape its CLI expects. Keep
   agent-CLI-agnostic — the structured form is the source of truth.

   Two entry shapes:
   - `{:mcp/server :mcp/tool}` — a tool exposed by an MCP server
   - plain keyword — a native tool from the agent CLI (e.g. `:Write`,
     needed for plan.edn / code container-promotion writes)

   Example wire formats per backend:
     claude  → --allowedTools \"mcp__context__context_read,Write,...\"
     cursor  → \"Mcp(artifact:context_read)\" in .cursor/cli.json
               (`cursor-permission-allow`)
     codex   → (unused; codex gets the role's own tools, `codex-supervision`)

   Iter-10 failure — bare names like `context_read` were passed to
   --allowedTools without the `mcp__<server>__` prefix, so every MCP
   call got permission-denied. Iter-15 follow-on — `Write` wasn't in
   the allowlist at all, so the planner's `.miniforge/plan.edn`
   Write was silently denied (model then narrated 'let me try Edit'
   and stalled). 2026-05-04 follow-on — `Edit` / `MultiEdit` were
   never added either; the implementer in the
   event-log-tool-visibility dogfood spent five repair iters
   producing patch text the CLI refused to apply, then a sixth
   iter discovered Write worked while Edit did not. Both issues trace
   back to keeping the structured form honest and adapters translating
   at the CLI boundary."
  ;; No `:submit` — the artifact is the worktree/container diff (promotion),
  ;; the definitive channel. Models trained to their native tools ignore an
  ;; opt-in submit tool anyway (84:0 in dogfood), and a submit-without-files
  ;; turn is exactly the empty-disk failure we want to eliminate. Files are
  ;; the def; the curator derives the summary from the diff.
  [{:mcp/server :context :mcp/tool :context_read}
   {:mcp/server :context :mcp/tool :context_grep}
   {:mcp/server :context :mcp/tool :context_glob}
   ;; Thesium Codex pull surface (SPEC §7.1). Push delivery is the
   ;; phase-start pin (phase-software-factory codex-pin); this lets an
   ;; agent RE-consult mid-run for a different situation.
   {:mcp/server :context :mcp/tool :consider_situation}
   ;; The explicit half of the §7.7 answer channel: records the agent's
   ;; answer to a presented peg (answers.edn beside context-reads.edn).
   {:mcp/server :context :mcp/tool :answer_peg}
   ;; Agent-agnostic write path: writes to the worktree + refreshes the cache,
   ;; needs no prior native Read (native Write/Edit require one, which the
   ;; implementer disallows to force the cache). context_write takes a whole
   ;; file, context_edit replaces one place in a file that exists.
   {:mcp/server :context :mcp/tool :context_write}
   {:mcp/server :context :mcp/tool :context_edit}
   ;; Native write tools: implementer needs all three patch shapes.
   ;; `Write` for full-file rewrites (planner's plan.edn, implementer
   ;; new files, releaser PR drafts). `Edit` for single-region patches.
   ;; `MultiEdit` for batched edits within one file. Roles that shouldn't
   ;; modify files filter via :disallowed-tools separately.
   :Write
   :Edit
   :MultiEdit])

(defn ^{:stratum 0} cleanup-cursor-mcp-config!
  "Remove artifact key from .cursor/mcp.json.
   Deletes the file if mcpServers becomes empty."
  [path]
  (let [f (io/file path)]
    (when (.exists f)
      (try
        (let [config (json/parse-string (slurp f))
              servers (dissoc (get config "mcpServers" {}) "artifact")
              config' (if (empty? servers)
                        (dissoc config "mcpServers")
                        (assoc config "mcpServers" servers))]
          (if (empty? config')
            (.delete f)
            (readers/replace-file! f (.getBytes ^String (json/generate-string config' {:pretty true}) "UTF-8"))))
        (catch Exception _ nil)))))

(defn ^{:stratum 0} hook-eval-command
  "The PreToolUse hook command for a session of `role` in the worktree
   `root`: the miniforge command `words` (e.g. [\"mf\"] or
   [\"bb\" \"miniforge\"]) running `hook-eval --role <role> --root <root>`,
   then `|| exit 2`. Claude runs the command
   through `sh -c` and blocks the tool call only on exit code 2, so a hook
   that cannot start (miniforge not on PATH, a crash before it replies)
   blocks too instead of letting the call through. A nil `role` leaves
   `--role` off, and hook-eval then refuses every tool; a nil `root`
   leaves `--root` off, and it refuses every file tool.

   A keyword role keeps its namespace (`:custom/implementer` becomes
   `--role custom/implementer`), so a role the policy does not list is
   refused rather than read as a listed role with the same name.

   A word holding anything beyond letters, digits and `_./:=@%+,-` is
   shell-quoted, so a checkout path with a space stays one argument."
  [words role root]
  (let [word (fn [w]
               (if (re-matches #"[A-Za-z0-9_./:=@%+,-]+" w)
                 w
                 (file-artifacts/shell-quote w)))]
    (str/join " " (concat (map word words)
                          ["hook-eval"]
                          (when role ["--role" (word (if (keyword? role)
                                                        (subs (str role) 1)
                                                        (str role)))])
                          (when root ["--root" (word (str root))])
                          ["||" "exit" "2"]))))

(defn ^{:stratum 0} pre-tool-use-settings
  "Claude Code settings that run `hook-cmd` before every tool call. Each
   PreToolUse entry is a matcher group, {\"matcher\" ... \"hooks\" [handler]},
   as https://code.claude.com/docs/en/hooks and the settings JSON schema
   require (the group's \"hooks\" key is required, and no other keys are
   allowed); \"*\" matches every tool. A handler placed directly in the
   PreToolUse array is not a valid entry, so Claude never runs it.

   `allowed-tools` (the role's tools in the tool policy) go into
   permissions.allow. A session runs Claude with `--setting-sources \"\"
   --permission-mode dontAsk`, so these are the only allow rules it has:
   a tool the role does not list is refused even if the hook let it by,
   and a call Claude's own checks would ask about is refused, not run.

   The handler sets \"onFailure\" \"block\" (Claude Code 2.1.295+), so a
   hook that times out or fails to answer blocks the call; by default
   Claude would fall back to the allow rules and run it."
  [hook-cmd allowed-tools]
  {"permissions" {"allow" (vec (sort allowed-tools))}
   "hooks" {"PreToolUse" [{"matcher" "*"
                           "hooks"   [{"type" "command"
                                       "command" hook-cmd
                                       "onFailure" "block"}]}]}})

(def ^{:stratum 0} ^:private codex-server-env-vars
  "The variables Codex must hand on to the context server it starts: it
   gives an MCP server only the ones named, besides a few such as PATH and
   HOME. The server reads the first; the miniforge CLI, when it runs the
   server, reads the second. Codex skips one that is not set."
  ["MINIFORGE_CODEX_PATH" "MINIFORGE_HOME"])

(defn ^{:stratum 0} role-allowed-tools
  "The tools `role` may call under the shipped tool policy, or none for a
   role it does not list."
  [role]
  (tool-supervisor/role-tools @tool-supervisor/tool-policy role))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} codex-supervision
  "What the llm client starts a Codex session of `role` with: the role's
   grants (`tool-supervisor/codex-grants`) and, as `:context-server`, how
   Codex starts miniforge's context server (`server-cmd`, with the
   variables it hands on). It goes on the command line because Codex does
   not load an untrusted project's .codex/config.toml."
  [role server-cmd]
  (assoc (tool-supervisor/codex-grants role)
         :context-server (assoc server-cmd :env-vars codex-server-env-vars)))

(defn ^{:stratum 1} cursor-git-dir-deny
  "Cursor `deny` rules for the git dir and common dir of the repository at
   `root` (`git-metadata-dirs`, run in the canonical `root` with this
   process's environment), or nil when git cannot say where they are. A
   `.git` file is not a link, and the `**/.git` rules of
   `cursor-protected-path-deny` cover only a dir named `.git`, so a git
   dir by another name had no rule: `gitdir: metadata`, a
   `--separate-git-dir`, or a worktree of a bare repository
   (`main.git/worktrees/<name>`, whose common dir `main.git` holds the
   repository's config and hooks). For each dir, `write-deny-rules` of its
   canonical path and, when that is under the canonical `root`, of the same
   path under `root` as written: Cursor matches the path a call writes,
   with no link followed."
  [root]
  (let [^java.nio.file.Path root (-> root fs/absolutize fs/normalize)
        canon (fn [^java.nio.file.Path p]
                (try+ (.toPath (.getCanonicalFile (.toFile p)))
                      (catch java.io.IOException _ p)))
        ^java.nio.file.Path croot (canon root)]
    (when-let [dirs (git-metadata-dirs croot (System/getenv))]
      (->> dirs
           (mapcat (fn [d] (let [^java.nio.file.Path c (canon (.normalize (.resolve croot ^String d)))]
                             (cond-> [c]
                               (.startsWith c croot) (conj (.resolve root (.relativize croot c)))))))
           (map str)
           distinct
           (mapcat write-deny-rules)
           vec))))

(defn ^{:stratum 1} write-cursor-mcp-config!
  "Write or update .cursor/mcp.json with mcpServers.artifact entry.

   If the file exists, merges into existing JSON. Creates .cursor/ dir if needed.
   An existing file that is not a JSON object is copied to
   `mcp.json.unparseable.bak` (never overwriting an earlier copy) before it is
   replaced, so the user's content is not silently lost.

   Returns the path to the config file."
  [config-root server-cmd]
  (let [{:keys [command args]} server-cmd
        config-file (cursor-mcp-file config-root)
        dir (.getParentFile config-file)
        backup-file (io/file dir (str "mcp.json" cursor-mcp-unparseable-backup-suffix))
        entry {"command" command "args" args}
        existing (when (.exists config-file)
                   (read-cursor-mcp-config config-file))
        config (assoc-in (or existing {}) ["mcpServers" "artifact"] entry)]
    (when (and (.exists config-file) (nil? existing) (not (.exists backup-file)))
      (fs/copy config-file backup-file {:copy-attributes true}))
    (.mkdirs dir)
    (readers/replace-file! config-file (.getBytes ^String (json/generate-string config {:pretty true}) "UTF-8"))
    (str config-file)))

(defn ^{:stratum 1} resolve-miniforge-command
  "Resolve the miniforge command to use for spawning subprocesses.

   Resolution order:
   1. MINIFORGE_CMD env var (explicit override, e.g. \"/usr/local/bin/mf\")
   2. [\"bb\" \"--config\" <root>/bb.edn \"--deps-root\" <root> \"miniforge\"]
      (dev mode — miniforge's own bb.edn in an ancestor directory)
   3. \"mf\" on PATH (installed binary: Homebrew, scoop, `bb install:local`)
   4. \"miniforge\" on PATH (full binary name)
   5. [\"bb\" \"miniforge\"] as a final fallback"
  []
  (let [bb-root (find-bb-root)]
    (cond
      ;; 1. Explicit override
      (System/getenv "MINIFORGE_CMD")
      [(System/getenv "MINIFORGE_CMD")]

      ;; 2. Prefer the current workspace in development and tests.
      bb-root
      ["bb" "--config" (str bb-root "/bb.edn") "--deps-root" bb-root "miniforge"]

      ;; 3. Installed binary on PATH, under the name the installers use
      (command-on-path? "mf")
      ["mf"]

      ;; 4. Installed binary under its full name
      (command-on-path? "miniforge")
      ["miniforge"]

      ;; 5. Last-resort fallback
      :else
      ["bb" "miniforge"])))

(defn- ^{:stratum 1} strip-codex-artifact-config
  "Remove the full mcp_servers.artifact subtree from a Codex TOML config.

   This strips both the root server block and any nested tables such as
   [mcp_servers.artifact.tools.context_read], which newer Codex builds treat
   as invalid if the parent server definition has already been removed."
  [content]
  (let [lines (str/split-lines content)]
    (loop [remaining lines
           cleaned []
           skipping? false]
      (if-let [line (first remaining)]
        (let [trimmed (str/trim line)]
          (cond
            (re-matches codex-artifact-table-pattern trimmed)
            (recur (rest remaining) cleaned true)

            (and skipping? (re-matches toml-table-pattern trimmed))
            (recur remaining cleaned false)

            skipping?
            (recur (rest remaining) cleaned true)

            :else
            (recur (rest remaining) (conj cleaned line) false)))
        (str/join "\n" cleaned)))))

;; MCP server command
(defn ^{:stratum 1} server-command
  "Build the MCP context server command for a given session directory.

   Returns {:command <string> :args [<string> ...]} suitable for MCP config JSON.

   Resolution order:
   1. MINIFORGE_MCP_CMD env var (explicit override)
   2. bb task (dev mode — miniforge's own bb.edn in an ancestor directory)
   3. mf context-server (production — bundled in the miniforge binary)
   4. miniforge context-server (fallback binary name)

   The server reads context-cache.edn from artifact-dir on startup and serves
   context_read/context_grep/context_glob, context_write and context_edit to
   the inner LLM agent. `workdir` (the agent's worktree) is what those two
   write to."
  ([artifact-dir source-root] (server-command artifact-dir source-root nil))
  ([artifact-dir source-root workdir]
   (let [mcp-args (cond-> ["--artifact-dir" artifact-dir]
                    source-root (into ["--source-root" source-root])
                    ;; Where context_write and context_edit write — the agent's
                    ;; worktree.
                    ;; Embedded in every backend's MCP config (claude/codex/
                    ;; cursor all launch the server via this same command).
                    workdir     (into ["--workdir" workdir]))
         bb-root  (find-bb-root)]
    (cond
      (System/getenv "MINIFORGE_MCP_CMD")
      {:command (System/getenv "MINIFORGE_MCP_CMD") :args mcp-args}

      bb-root
      {:command "bb"
       :args (into ["--config" (str bb-root "/bb.edn")
                    "--deps-root" bb-root
                    "mcp-context-server"]
                   mcp-args)}

      (command-on-path? "mf")
      {:command "mf" :args (into ["context-server"] mcp-args)}

      :else
      {:command "miniforge" :args (into ["context-server"] mcp-args)}))))

(defn ^{:stratum 1} cursor-permission-allow
  "Cursor `allow` rules for a session: the auto-approved `mcp-tools`, minus
   any native tool the role disallows, translated to Cursor rule strings.

   Leaving a tool out of this list restricts nothing: under `--force`, which
   `cli-args/cursor-args` passes, the Cursor CLI approves every tool call no
   `deny` rule blocks. A role's restrictions are `cursor-permission-role-deny`
   and `cursor-mcp-role-deny`.

   Cursor maps Write/Edit/MultiEdit onto one Write(**) rule, so disallowing
   ANY of them drops Write(**) entirely (a finer-grained Claude distinction
   like 'Edit-but-not-Write' cannot be represented here)."
  [allowed-tools disallowed-tools]
  (let [disallowed     (set (map name disallowed-tools))
        write-blocked? (some #(contains? disallowed (name %)) cursor-write-tools)
        keep?          (fn [tool]
                         (cond
                           (map? tool)               true
                           (cursor-write-tools tool) (not write-blocked?)
                           :else                     (not (contains? disallowed (name tool)))))]
    (->> allowed-tools
         (filter keep?)
         (keep mcp-tool->cursor-permission)
         distinct
         vec)))

(defn ^{:stratum 1} cursor-permission-role-deny
  "Cursor `deny` rules for the native tools a role drops: each of
   `disallowed-tools` through `mcp-tool->cursor-permission`, the mapping
   `cursor-permission-allow` uses. A dropped tool with no Cursor rule form
   adds no rule.

   `Read(**)` is denied only to a role that `Write(**)` is denied to.
   Cursor's edit tool can fail on a read denial (its `EditResult` has a
   `read_permission_denied` case), so the deny would likely stop a writing
   role's edits. And a role that can write a file can already read it: a
   delete sends the file's content to Cursor's server, and Cursor's grep
   returns its lines."
  [disallowed-tools]
  (let [deny (->> disallowed-tools
                  (map (comp keyword name))
                  (keep mcp-tool->cursor-permission)
                  distinct
                  vec)]
    (if (some #{"Write(**)"} deny)
      deny
      (filterv #(not= "Read(**)" %) deny))))

(defn ^{:stratum 1} cursor-mcp-role-deny
  "Cursor `deny` rules for the MCP tools of `mcp-tools` that `role-tools`,
   a role's tools in the tool policy (`role-allowed-tools`), does not
   list by their Claude names (`mcp__<server>__<tool>`): `context_write`
   and `context_edit` for the reviewer. Every one of them for a role the
   policy does not list (nil), as the Claude hook refuses every tool for such
   a role."
  [role-tools]
  (let [allowed (set role-tools)]
    (->> mcp-tools
         (filter map?)
         (remove #(allowed (str "mcp__" (name (:mcp/server %)) "__" (name (:mcp/tool %)))))
         (keep mcp-tool->cursor-permission)
         vec)))

(defn ^{:stratum 1} cursor-managed-deny
  "The `deny` rules every Cursor session gets, whatever its role:
   `cursor-protected-path-deny` of the tool policy's
   :tool/managed-config-paths, then `cursor-permission-deny`."
  []
  (into (cursor-protected-path-deny (:tool/managed-config-paths @tool-supervisor/tool-policy))
        cursor-permission-deny))

(defn ^{:stratum 1} restore-config!
  "Put a project config file the session wrote back as it was before the
   session: its pre-session bytes (`original`), or no file when there was
   none. Only while the file still holds exactly the bytes the session
   wrote (`written`): a file the agent changed since is left to the
   cleanup that removes just the session's entry. The bytes go to a temp
   file moved over `path` (`readers/replace-file!`), never through a
   link there. Returns true when it restored the file, false otherwise
   (also when the restore failed)."
  [path {:keys [original written]}]
  (try+
   (let [current (file-bytes path)]
     (if (and written current (java.util.Arrays/equals ^bytes written ^bytes current))
       (do (if original
             (readers/replace-file! path original)
             (fs/delete-if-exists path))
           true)
       false))
   (catch Exception _ false)))

;------------------------------------------------------------------------------ Layer 2

;; MCP config generation
(defn ^{:stratum 2} write-codex-mcp-config!
  "Write or update .codex/config.toml with [mcp_servers.artifact] block.

   If the file exists and already has an [mcp_servers.artifact] block,
   replaces it. Otherwise appends the block. Creates .codex/ dir if needed.

   Sets `required = true` per Codex's config-reference so startup fails
   loudly if our MCP server can't initialize, rather than silently
   running with the artifact server absent. This mirrors Claude's
   behavior when --mcp-config can't be loaded.

   Returns the path to the config file."
  [config-root server-cmd]
  (let [{:keys [command args]} server-cmd
        config-file (codex-config-file config-root)
        dir (.getParentFile config-file)
        block-header "[mcp_servers.artifact]"
        block (str block-header "\n"
                   "command = " (json/generate-string command) "\n"
                   "args = " (json/generate-string args) "\n"
                   "default_tools_approval_mode = \"approve\"\n"
                   "required = true\n")]
    (.mkdirs dir)
    (readers/replace-file! config-file
                           (.getBytes ^String (if (.exists config-file)
                                                (let [preserved (-> (slurp config-file)
                                                                    strip-codex-artifact-config
                                                                    str/trim)]
                                                  (if (str/blank? preserved)
                                                    block
                                                    (str preserved "\n\n" block)))
                                                block)
                                      "UTF-8"))
    (str config-file)))

(defn ^{:stratum 2} write-cursor-permissions!
  "Write .cursor/cli.json with `role`'s permission rules.

   `allowed-tools` is the agent-agnostic auto-approve set (`mcp-tools`);
   `disallowed-tools` names native tools the role must not call.

   Cursor runs with `--force`, which approves every tool call no `deny`
   rule blocks, so a role's restrictions are deny rules: one for each
   native tool it drops (`cursor-permission-role-deny`) and one for each
   MCP tool its tool policy does not list (`cursor-mcp-role-deny`), next
   to the project's deny rules, the managed ones (`cursor-managed-deny`)
   and those for where links lead from the managed paths
   (`cursor-linked-path-deny`), and `git-deny`, the rules for the
   repository's git dir and common dir (`cursor-git-dir-deny`, computed
   when not passed). When git cannot say where those are, `git-deny` is
   nil and the file has none of them; Cursor's check
   (`artifact-session/write-cursor-permissions-for-session!`) then writes
   no file and refuses Cursor. A rewrite keeps the denies already in
   the file, so within a session they only grow. The allow list is
   `cursor-permission-allow` of `allowed-tools` and `disallowed-tools`
   only; the project's allows are not carried in.

   The file holds `permissions` and nothing else: the Cursor CLI accepts
   no other key from a project file and exits when it finds one, so
   another project key would stop the session, and a key a later CLI
   accepts cannot widen it. The session keeps the exact pre-session bytes
   in memory (`:mcp-config-restore`) and cleanup puts them back
   (`cleanup-cursor-permissions!`), so the project's file comes back
   byte-for-byte. Returns the path to the config file."
  ([config-root role allowed-tools disallowed-tools]
   (write-cursor-permissions! config-root role allowed-tools disallowed-tools
                              (cursor-git-dir-deny (or config-root (System/getProperty "user.dir")))))
  ([config-root role allowed-tools disallowed-tools git-deny]
   (let [root          (or config-root (System/getProperty "user.dir"))
         dir           (io/file root ".cursor")
         config-file   (io/file dir "cli.json")
         allow         (cursor-permission-allow allowed-tools disallowed-tools)
         role-deny     (cursor-permission-role-deny disallowed-tools)
         mcp-deny      (cursor-mcp-role-deny (role-allowed-tools role))
         managed-deny  (cursor-managed-deny)
         linked-deny   (cursor-linked-path-deny root (:tool/managed-config-paths @tool-supervisor/tool-policy))
         existing      (when (.exists config-file)
                         (try (json/parse-string (slurp config-file))
                              (catch Exception _ {})))
         user-deny     (remove (set managed-deny) (get-in existing ["permissions" "deny"] []))
         config        {"permissions" {"allow" allow
                                       "deny" (vec (distinct (concat user-deny role-deny mcp-deny
                                                                     managed-deny linked-deny git-deny)))}}]
     (.mkdirs dir)
     (readers/replace-file! config-file (.getBytes ^String (json/generate-string config {:pretty true}) "UTF-8"))
     (str config-file))))

(defn ^{:stratum 2} write-claude-settings!
  "Write Claude CLI settings JSON with PreToolUse hook for supervision.

   The hook runs `hook-eval --role <role> --root <workdir>` on the
   command `resolve-miniforge-command` returns (e.g. `mf hook-eval --role
   implementer --root /work/repo`), which reads the tool request from
   stdin and returns allow/deny on stdout (`hook-eval-command`).

   Returns the path to the settings file."
  [session-dir role workdir]
  (let [hook-command (hook-eval-command (resolve-miniforge-command) role workdir)
        path (str session-dir "/claude-settings.json")]
    (spit path (json/generate-string (pre-tool-use-settings hook-command (role-allowed-tools role))
                                     {:pretty true}))
    path))

;; High-level session helpers
(defn ^{:stratum 2} cleanup-codex-mcp-config!
  "Remove [mcp_servers.artifact] block from .codex/config.toml.
   Deletes the file if it becomes empty."
  [path]
  (let [f (io/file path)]
    (when (.exists f)
      (let [cleaned (-> (slurp f) strip-codex-artifact-config str/trim)]
        (if (str/blank? cleaned)
          (.delete f)
          (readers/replace-file! f (.getBytes (str cleaned "\n") "UTF-8")))))))
