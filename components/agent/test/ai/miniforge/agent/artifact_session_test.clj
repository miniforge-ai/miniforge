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
(ns ai.miniforge.agent.artifact-session-test
  (:require [clojure.test :as test :refer [deftest testing is]]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [cheshire.core :as json]
            [ai.miniforge.agent.artifact-session :as session]
            [ai.miniforge.agent.artifact-session.cli-config :as cli-config]
            [ai.miniforge.agent.capsule-session-support :as support]
            [ai.miniforge.agent.implementer.session :as implementer-session]
            [ai.miniforge.agent.planner.session :as planner-session]
            [ai.miniforge.agent.releaser :as releaser]
            [ai.miniforge.agent.reviewer.session :as reviewer-session]
            [ai.miniforge.agent.tester :as tester]
            [ai.miniforge.agent.tool-supervisor :as tool-supervisor]))

;------------------------------------------------------------------------------ Layer 0

;; Test fixtures and factories
(def ^{:stratum 0} ^:private default-uuid-str
  "Stable UUID literal used across artifact fixtures. Real values are random;
   tests pin a constant so assertions can compare against a known UUID."
  "550e8400-e29b-41d4-a716-446655440000")

;; Session lifecycle tests
(deftest ^{:stratum 0} create-session-test
  (testing "creates temp dir and returns session map"
    (let [s (session/create-session!)]
      (try
        (is (string? (:dir s)))
        (is (string? (:mcp-config-path s)))
        (is (string? (:artifact-path s)))
        (is (map? (:pre-session-snapshot s)))
        (is (.exists (io/file (:dir s))))
        (is (.startsWith (:dir s) (System/getProperty "java.io.tmpdir")))
        (is (.endsWith (:mcp-config-path s) "/mcp-config.json"))
        (is (.endsWith (:artifact-path s) "/artifact.edn"))
        (finally
          (session/cleanup-session! s)))))

  (testing ":explicit-workdir? is false when no workdir provided"
    ;; The JVM CWD fallback must not be treated as an explicit workdir —
    ;; otherwise stale .miniforge/ artifacts in the dev workspace pollute
    ;; the worktree-artifacts scan and suppress the WARN signal.
    (let [s (session/create-session!)]
      (try
        (is (false? (:explicit-workdir? s))
            "no-arg create-session! must set :explicit-workdir? false")
        (finally
          (session/cleanup-session! s)))))

  (testing ":explicit-workdir? is true when workdir explicitly provided"
    (let [s (session/create-session! {:workdir "/tmp"})]
      (try
        (is (true? (:explicit-workdir? s))
            "create-session! with explicit :workdir must set :explicit-workdir? true")
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 0} validate-session-test
  (testing "valid session passes"
    (let [result (session/validate-session {:dir "/tmp/x"
                                            :mcp-config-path "/tmp/x/mcp-config.json"
                                            :artifact-path "/tmp/x/artifact.edn"})]
      (is (:valid? result))))

  (testing "missing keys fail"
    (let [result (session/validate-session {:dir "/tmp/x"})]
      (is (not (:valid? result)))
      (is (some? (:errors result)))))

  (testing "empty string values fail"
    (let [result (session/validate-session {:dir ""
                                            :mcp-config-path "/tmp/x/c.json"
                                            :artifact-path "/tmp/x/a.edn"})]
      (is (not (:valid? result)))))

  (testing "empty map fails"
    (let [result (session/validate-session {})]
      (is (not (:valid? result))))))

;; MCP config generation tests
(deftest ^{:stratum 0} write-mcp-config-test
  (testing "writes valid JSON with mcpServers.artifact.command and --artifact-dir"
    (let [s (session/create-session!)]
      (try
        (session/write-mcp-config! s)
        (let [config-str (slurp (:mcp-config-path s))
              config (json/parse-string config-str true)]
          (is (map? config))
          (is (= "bb" (get-in config [:mcpServers :context :command])))
          (let [args (get-in config [:mcpServers :context :args])]
            (is (vector? args))
            (is (some #(= "--artifact-dir" %) args))
            (is (some #(= (:dir s) %) args))))
        (finally
          (session/cleanup-session! s)))))

  (testing "returns session for threading (with mcp-allowed-tools added)"
    (let [s (session/create-session!)]
      (try
        (let [result (session/write-mcp-config! s)]
          (is (= (:dir s) (:dir result)))
          (is (= (:mcp-config-path s) (:mcp-config-path result)))
          (is (= (:artifact-path s) (:artifact-path result)))
          (is (vector? (:mcp-allowed-tools result)))
          ;; Mixed-shape: MCP entries are {:mcp/server :mcp/tool} maps;
          ;; native entries are bare keywords. Adapters translate.
          (is (every? #(or (map? %) (keyword? %)) (:mcp-allowed-tools result))))
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 0} read-artifact-missing-file-test
  (testing "returns nil when file does not exist"
    (let [s (session/create-session!)]
      (try
        (is (nil? (session/read-artifact s)))
        (finally
          (session/cleanup-session! s)))))

  (testing "does NOT emit ERROR to stderr when MCP file is absent"
    ;; Worktree-promotion is the primary submission channel; a missing MCP
    ;; artifact file is not an error on its own. run-session emits WARN only
    ;; when BOTH sources are empty.
    (let [s   (session/create-session!)
          err (java.io.StringWriter.)]
      (try
        (binding [*err* err]
          (session/read-artifact s))
        (is (not (str/includes? (str err) "ERROR"))
            "read-artifact must not emit ERROR when artifact file is missing")
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 0} read-artifact-invalid-edn-test
  (testing "returns nil for invalid EDN (no throw)"
    (let [s (session/create-session!)]
      (try
        (spit (:artifact-path s) "{{{invalid not edn")
        (is (nil? (session/read-artifact s)))
        (finally
          (session/cleanup-session! s))))))

;------------------------------------------------------------------------------ Layer 2.1
;; Worktree artifact tests — container-promotion submission path
(defn- ^{:stratum 0} make-worktree-with-plan [plan-edn-str]
  (let [wt (io/file (System/getProperty "java.io.tmpdir")
                    (str "mf-wt-test-" (random-uuid)))
        _  (.mkdirs (io/file wt ".miniforge"))]
    (when plan-edn-str
      (spit (io/file wt ".miniforge" "plan.edn") plan-edn-str))
    (.getPath wt)))

(defn- ^{:stratum 0} writing-plan
  "A with-session body that writes `plan-edn-str` to .miniforge/plan.edn
   in the session's worktree, as an agent does, and returns `result`."
  [plan-edn-str result]
  (fn [session]
    (spit (io/file (:workdir session) ".miniforge" "plan.edn") plan-edn-str)
    result))

(deftest ^{:stratum 0} read-worktree-artifact-nil-args-test
  (testing "returns nil for nil workdir or nil role (no throw)"
    (is (nil? (session/read-worktree-artifact nil :plan)))
    (is (nil? (session/read-worktree-artifact "/tmp" nil)))
    (is (nil? (session/read-worktree-artifact nil nil)))))

;------------------------------------------------------------------------------ Layer 1.5
;; Multi-backend MCP config tests
;;
;; These tests use isolated temp directories to avoid conflicts with
;; concurrent test runs that also call write-mcp-config! (e.g. workflow tests).
(deftest ^{:stratum 0} write-mcp-config-tracks-cleanup-files-test
  (testing "session has :mcp-cleanup-files after write-mcp-config!"
    (let [s (-> (session/create-session!) session/write-mcp-config!)]
      (try
        (is (vector? (:mcp-cleanup-files s)))
        (is (= 3 (count (:mcp-cleanup-files s))))
        (is (some #(str/ends-with? % "config.toml") (:mcp-cleanup-files s)))
        (is (some #(str/ends-with? % "mcp.json") (:mcp-cleanup-files s)))
        (is (some #(str/ends-with? % "cli.json") (:mcp-cleanup-files s)))
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 0} write-codex-mcp-config-test
  (testing "writes .codex/config.toml tracked in cleanup files"
    (let [s (-> (session/create-session!) session/write-mcp-config!)
          codex-file (first (filter #(str/ends-with? % "config.toml")
                                    (:mcp-cleanup-files s)))]
      (try
        ;; Verify the codex path is tracked for cleanup
        (is (some? codex-file))
        (is (str/ends-with? codex-file "config.toml"))
        ;; Verify the artifact block is marked required so Codex fails
        ;; loudly if our MCP server can't initialize, instead of silently
        ;; running without it.
        (let [content (slurp codex-file)]
          (is (str/includes? content "[mcp_servers.artifact]"))
          (is (str/includes? content "default_tools_approval_mode = \"approve\""))
          (is (str/includes? content "required = true")))
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 0} write-cursor-mcp-config-test
  (testing "writes .cursor/mcp.json tracked in cleanup files"
    (let [s (-> (session/create-session!) session/write-mcp-config!)
          cursor-file (first (filter #(str/ends-with? % "mcp.json")
                                     (:mcp-cleanup-files s)))]
      (try
        ;; Verify the cursor path is tracked for cleanup
        (is (some? cursor-file))
        (is (str/ends-with? cursor-file "mcp.json"))
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 0} write-cursor-mcp-config-preserves-unparseable-test
  (let [tmp (java.nio.file.Files/createTempDirectory
             "cursor-mcp" (make-array java.nio.file.attribute.FileAttribute 0))
        dir (io/file (str tmp) ".cursor")
        config-file (io/file dir "mcp.json")
        backup-file (io/file dir "mcp.json.unparseable.bak")
        server-cmd {:command "mf" :args ["mcp"]}]
    (try
      (.mkdirs dir)
      (testing "an unparseable mcp.json is backed up before being replaced"
        (spit config-file "{not json")
        (cli-config/write-cursor-mcp-config! (str tmp) server-cmd)
        (is (= "{not json" (slurp backup-file)))
        (is (= "mf" (get-in (json/parse-string (slurp config-file))
                            ["mcpServers" "artifact" "command"]))))
      (testing "a second write does not clobber the first backup"
        (spit config-file "[1,2]")
        (cli-config/write-cursor-mcp-config! (str tmp) server-cmd)
        (is (= "{not json" (slurp backup-file))))
      (testing "content trailing a complete JSON object is not silently dropped"
        (.delete backup-file)
        (spit config-file "{} {\"important\":\"keep\"}")
        (cli-config/write-cursor-mcp-config! (str tmp) server-cmd)
        (is (= "{} {\"important\":\"keep\"}" (slurp backup-file))))
      (testing "a blank mcp.json holds nothing to keep and is not backed up"
        (.delete backup-file)
        (spit config-file " \n")
        (cli-config/write-cursor-mcp-config! (str tmp) server-cmd)
        (is (not (.exists backup-file)))
        (is (= "mf" (get-in (json/parse-string (slurp config-file))
                            ["mcpServers" "artifact" "command"]))))
      (testing "a valid mcp.json is merged and not backed up"
        (.delete backup-file)
        (spit config-file (json/generate-string {"mcpServers" {"other" {"command" "x"}}}))
        (cli-config/write-cursor-mcp-config! (str tmp) server-cmd)
        (is (not (.exists backup-file)))
        (is (= #{"other" "artifact"}
               (set (keys (get (json/parse-string (slurp config-file)) "mcpServers"))))))
      (finally
        (doseq [f [config-file backup-file dir (io/file (str tmp))]] (.delete f))))))

(deftest ^{:stratum 0} cursor-permission-allow-test
  (testing "mcp-tools translate to Mcp(...) + Write(**) rules"
    (let [allow (session/cursor-permission-allow session/mcp-tools nil)]
      (is (some #(= "Mcp(artifact:context_read)" %) allow))
      (is (some #(= "Write(**)" %) allow))
      (testing "Write/Edit/MultiEdit collapse to a single Write(**) rule"
        (is (= 1 (count (filter #(= "Write(**)" %) allow)))))))
  (testing "disallowing all write tools drops the write allow"
    (let [allow (session/cursor-permission-allow session/mcp-tools ["Write" "Edit" "MultiEdit"])]
      (is (not (some #(= "Write(**)" %) allow)))
      (is (some #(str/starts-with? % "Mcp(") allow))))
  (testing "disallowing ANY write tool drops Write(**) (Cursor can't distinguish)"
    (doseq [blocked [["Write"] ["Edit"] ["MultiEdit"]]]
      (let [allow (session/cursor-permission-allow session/mcp-tools blocked)]
        (is (not (some #(= "Write(**)" %) allow))
            (str "Write(**) should be dropped when disallowing " blocked))))))

(deftest ^{:stratum 0} cursor-mcp-rules-name-the-mcp-json-key-test
  (testing "every Mcp(server:tool) rule names the key .cursor/mcp.json gives miniforge's server, which is what Cursor matches"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir") (str "cursor-mcp-key-" (random-uuid)))]
      (try
        (.mkdirs tmp)
        (let [servers (-> (cli-config/write-cursor-mcp-config! (str tmp) {:command "bb" :args []})
                          slurp json/parse-string (get "mcpServers") keys set)
              perms   (-> (session/write-cursor-permissions! (str tmp) :reviewer session/mcp-tools nil)
                          slurp json/parse-string (get "permissions"))
              mcp     (filter #(str/starts-with? % "Mcp(") (concat (get perms "allow") (get perms "deny")))]
          (is (= 9 (count mcp)) "seven allows and the reviewer's two write denies")
          (is (every? #(servers (second (re-find #"^Mcp\(([^:]+):" %))) mcp) (pr-str mcp)))
        (finally
          (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} cursor-protected-path-deny-test
  (testing "the tool policy's managed config files and .git, each as **/P and **/P/**; a directory listed for its links adds no rule"
    (let [deny (set (cli-config/cursor-protected-path-deny
                     (:tool/managed-config-paths @tool-supervisor/tool-policy)))]
      (doseq [p [".git" ".claude/settings.json" ".claude/settings.local.json" ".mcp.json" ".codex/config.toml"
                 ".cursor/mcp.json" ".cursor/cli.json" ".opencode/opencode.json" ".opencode/opencode.jsonc"
                 "opencode.json" "opencode.jsonc" ".miniforge-session" ".miniforge/context-cache.edn"]]
        (is (contains? deny (str "Write(**/" p ")")) p)
        (is (contains? deny (str "Write(**/" p "/**)")) p))
      (is (= 174 (count deny)) "13 paths in all their spellings, 87, each as **/P and **/P/**")
      (is (not-any? deny ["Write(**/.cursor)" "Write(**/.cursor/**)" "Write(**/.claude/**)" "Write(**/.codex/**)"
                          "Write(**/.miniforge/**)"]))))
  (testing "every session gets them, before the secret-file denies"
    (is (= (into (cli-config/cursor-protected-path-deny
                  (:tool/managed-config-paths @tool-supervisor/tool-policy))
                 session/cursor-permission-deny)
           (cli-config/cursor-managed-deny)))))

(deftest ^{:stratum 0} cursor-mcp-deny-from-each-roles-tool-policy-test
  (testing "each role's tool policy gives its MCP denies: only the reviewer lacks context_write and context_edit"
    (doseq [[role expected] [[:reviewer #{"Mcp(artifact:context_write)" "Mcp(artifact:context_edit)"}]
                             [:planner #{}] [:implementer #{}]
                             [:tester #{}] [:releaser #{}]]]
      (is (= expected (set (cli-config/cursor-mcp-role-deny (cli-config/role-allowed-tools role)))) (str role))))
  (testing "a role the policy does not list denies every MCP tool, as the hook refuses every tool for it"
    (is (= (set (keep #(when (map? %) (str "Mcp(artifact:" (name (:mcp/tool %)) ")")) session/mcp-tools))
           (set (cli-config/cursor-mcp-role-deny nil))))))

(deftest ^{:stratum 0} write-cursor-permissions-test
  (testing "writes .cursor/cli.json with allow + managed-deny baseline"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir")
                       (str "cursor-perms-" (random-uuid)))]
      (try
        (.mkdirs tmp)
        (let [path   (session/write-cursor-permissions! (str tmp) :implementer session/mcp-tools nil)
              config (json/parse-string (slurp path))]
          (is (str/ends-with? path "cli.json"))
          (is (contains? (set (get-in config ["permissions" "allow"])) "Write(**)"))
          (is (= (set (cli-config/cursor-managed-deny))
                 (set (get-in config ["permissions" "deny"])))))
        (finally
          (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} write-cursor-permissions-role-deny-test
  (let [tmp     (io/file (System/getProperty "java.io.tmpdir") (str "cursor-perms-deny-" (random-uuid)))
        managed (set (cli-config/cursor-managed-deny))
        deny-of (fn deny-of
                  ([disallowed] (deny-of :implementer disallowed))
                  ([role disallowed]
                   (let [root (io/file tmp (str (random-uuid)))]
                     (.mkdirs root)
                     (-> (session/write-cursor-permissions! (str root) role session/mcp-tools disallowed)
                         slurp
                         json/parse-string
                         (get-in ["permissions" "deny"])
                         set))))]
    (try
      (testing "under --force only deny rules restrict Cursor: a reviewer-shaped role denies shell, reads and writes"
        (is (= (into managed ["Shell(*)" "Read(**)" "Write(**)"])
               (deny-of ["Read" "Grep" "Glob" "LS" "Agent" "Bash" "Write" "Edit" "MultiEdit"])))
        (is (= (into managed ["Shell(*)" "Read(**)" "Write(**)" "Mcp(artifact:context_write)" "Mcp(artifact:context_edit)"])
               (deny-of :reviewer ["Read" "Grep" "Glob" "LS" "Agent" "Bash" "Write" "Edit" "MultiEdit"]))
            "the reviewer's tool policy also drops context_write and context_edit"))
      (testing "a role that keeps Write(**) gets no Read(**): Cursor's edit tool reads the file it edits"
        (is (= managed (deny-of ["Read" "Grep" "Glob" "LS" "Agent"])) "implementer-shaped")
        (is (= managed (deny-of ["Read" "Grep" "Glob" "WebSearch" "WebFetch" "LS"])) "tester-shaped")
        (is (= (conj managed "Shell(*)") (deny-of ["Read" "Bash" "Grep" "Glob" "Agent" "LS"])) "planner-shaped"))
      (testing "a role that drops any write tool loses Write(**) and keeps the Read(**) deny"
        (is (= (into managed ["Read(**)" "Write(**)"]) (deny-of ["Read" "Edit"]))))
      (testing "a role with no disallowed tools adds no role deny"
        (is (= managed (deny-of nil)))
        (is (= managed (deny-of []))))
      (testing "a dropped tool with no Cursor rule form adds no deny"
        (is (= managed (deny-of ["Grep" "Glob" "LS" "Agent" "WebSearch" "WebFetch"]))))
      (finally
        (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f))))))

(deftest ^{:stratum 0} cursor-role-deny-from-each-roles-own-list-test
  (testing "each role's own disallowed-tools give its Cursor deny rules; only the reviewer, which cannot write, denies Read(**)"
    (doseq [[tools expected] [[#'reviewer-session/reviewer-disallowed-tools #{"Read(**)" "Shell(*)" "Write(**)"}]
                              [#'planner-session/planner-disallowed-tools #{"Shell(*)"}]
                              [#'implementer-session/implementer-disallowed-tools #{}]
                              [#'tester/tester-disallowed-tools #{}]
                              [#'releaser/releaser-disallowed-tools #{"Shell(*)"}]]]
      (is (= expected (set (cli-config/cursor-permission-role-deny @tools))) (str (symbol tools))))))

(deftest ^{:stratum 0} write-cursor-permissions-narrows-on-rewrite-test
  (testing "rewriting with a narrower disallow set shrinks the allowlist"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir")
                       (str "cursor-perms-narrow-" (random-uuid)))]
      (try
        (.mkdirs tmp)
        ;; First write: full allow (no disallow) includes Write(**).
        (session/write-cursor-permissions! (str tmp) :implementer session/mcp-tools nil)
        (let [path (str (io/file tmp ".cursor" "cli.json"))]
          (is (some #(= "Write(**)" %)
                    (get-in (json/parse-string (slurp path)) ["permissions" "allow"])))
          ;; Rewrite disallowing Write: managed Write(**) is stripped, MCP stays.
          (session/write-cursor-permissions! (str tmp) :implementer session/mcp-tools ["Write" "Edit" "MultiEdit"])
          (let [allow (get-in (json/parse-string (slurp path)) ["permissions" "allow"])]
            (is (not (some #(= "Write(**)" %) allow)))
            (is (some #(str/starts-with? % "Mcp(") allow))))
        (finally
          (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} write-cursor-permissions-for-session-test
  (testing "no-op for capsule sessions"
    (is (nil? (session/write-cursor-permissions-for-session!
               {:capsule? true :config-root "/tmp/should-not-write"} ["Write"]))))
  (testing "host session writes to its config-root"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir")
                       (str "cursor-perms-session-" (random-uuid)))]
      (try
        (.mkdirs tmp)
        (shell/sh "git" "init" "-q" (str tmp)
                  :env (into {} (remove #(str/starts-with? (key %) "GIT_") (System/getenv))))
        (let [path (session/write-cursor-permissions-for-session!
                    {:config-root (str tmp) :mcp-allowed-tools session/mcp-tools}
                    ["Write" "Edit" "MultiEdit"])
              allow (get-in (json/parse-string (slurp path)) ["permissions" "allow"])]
          (is (str/ends-with? path "cli.json"))
          (is (not (some #(= "Write(**)" %) allow))))
        (finally
          (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f))))))
  (testing "the rewrite takes the session's role: the reviewer's file denies context_write and context_edit, the implementer's no MCP tool"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir") (str "cursor-perms-session-role-" (random-uuid)))
          mcp-deny (fn [role]
                     (->> (session/write-cursor-permissions-for-session!
                           {:config-root (str (doto (io/file tmp (name role)) .mkdirs))
                            :mcp-allowed-tools session/mcp-tools :role role} [])
                          slurp json/parse-string (#(get-in % ["permissions" "deny"]))
                          (filterv #(str/starts-with? % "Mcp("))))]
      (try
        (.mkdirs tmp)
        (shell/sh "git" "init" "-q" (str tmp)
                  :env (into {} (remove #(str/starts-with? (key %) "GIT_") (System/getenv))))
        (is (= ["Mcp(artifact:context_write)" "Mcp(artifact:context_edit)"] (mcp-deny :reviewer)))
        (is (= [] (mcp-deny :implementer)))
        (finally
          (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} cleanup-cursor-permissions-restores-original-test
  (testing "cleanup restores a pre-existing cli.json byte-for-byte"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir")
                       (str "cursor-perms-restore-" (random-uuid)))
          dir (io/file tmp ".cursor")
          cli (io/file dir "cli.json")
          cleanup-fn @#'session/cleanup-cursor-permissions!]
      (try
        (.mkdirs dir)
        ;; A user rule that is byte-identical to a managed rule — the case the
        ;; old string-stripping cleanup could not preserve.
        (let [original (json/generate-string {"permissions" {"allow" ["Shell(git)" "Write(**)"]}})]
          (spit cli original)
          (session/write-cursor-permissions! (str tmp) :implementer session/mcp-tools ["Write" "Edit" "MultiEdit"])
          (is (not= original (slurp cli)) "writer mutates the live file")
          (cleanup-fn (str cli) (.getBytes original))
          (is (= original (slurp cli)) "cleanup restores the exact original")
          (is (= ["cli.json"] (vec (.list dir))) "no other file is left in .cursor"))
        (finally
          (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} session-allow-list-is-the-roles-only-test
  (testing "a project cli.json with broad allows and another key: the session file holds the role's allow and only permissions; cleanup restores it"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir")
                       (str "cursor-perms-broad-" (random-uuid)))
          cli (io/file tmp ".cursor" "cli.json")
          original (json/generate-string {"permissions" {"allow" ["Shell(*)" "Write(**)" "Read(**)"]
                                                         "deny" ["Shell(rm)"]
                                                         "comment" "a project note"}
                                          "approvalMode" "unrestricted"})
          disallowed ["Write" "Edit" "MultiEdit"]]
      (try
        (.mkdirs (.getParentFile cli))
        (shell/sh "git" "init" "-q" (str tmp)
                  :env (into {} (remove #(str/starts-with? (key %) "GIT_") (System/getenv))))
        (spit cli original)
        (let [s (session/write-mcp-config! (assoc (session/create-session! {:workdir (str tmp)}) :role :implementer))]
          (is (= (cli-config/cursor-permission-allow session/mcp-tools nil)
                 (get-in (json/parse-string (slurp cli)) ["permissions" "allow"]))
              "the session's first write, with no role's disallowed tools, adds no project allow")
          (is (= ["permissions"] (keys (json/parse-string (slurp cli)))) "the first write keeps no other project key")
          (session/write-cursor-permissions-for-session! s disallowed)
          (let [perms (get (json/parse-string (slurp cli)) "permissions")]
            (is (= (cli-config/cursor-permission-allow session/mcp-tools disallowed) (get perms "allow")))
            (is (not-any? #{"Shell(*)" "Write(**)" "Read(**)"} (get perms "allow")))
            (is (= (set (concat ["Shell(rm)" "Write(**)"] (cli-config/cursor-managed-deny)
                                (cli-config/cursor-git-dir-deny (str tmp))))
                   (set (get perms "deny")))
                "the project's deny, the role's write deny, the managed denies and the git dir denies")
            (is (= #{"allow" "deny"} (set (keys perms))) "permissions holds no other project key")
            (is (= ["permissions"] (keys (json/parse-string (slurp cli)))) "nor does the role's rewrite"))
          (session/cleanup-session! s))
        (is (= original (slurp cli)) "cleanup restores the project's exact bytes")
        (finally
          (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} cleanup-restores-project-cursor-mcp-json-bytes-test
  (testing "a session puts a project's .cursor/mcp.json back byte for byte after the role's rewrite, and deletes one it created"
    (let [tmp      (io/file (System/getProperty "java.io.tmpdir") (str "cursor-mcp-restore-" (random-uuid)))
          mcp      (io/file tmp ".cursor" "mcp.json")
          original "{\"mcpServers\":{\"other\":{\"command\":\"x\"}}}"
          run-session! #(let [s (-> (session/create-session! {:workdir (str tmp)}) (assoc :role :reviewer) session/write-mcp-config!)]
                      (is (contains? (get (json/parse-string (slurp mcp)) "mcpServers") "artifact"))
                      (is (= ["Mcp(artifact:context_write)" "Mcp(artifact:context_edit)"]
                             (filter (fn [rule] (str/starts-with? rule "Mcp("))
                                     (get-in (json/parse-string (slurp (io/file tmp ".cursor" "cli.json")))
                                             ["permissions" "deny"])))
                          "the session's first write takes its role: the reviewer's MCP denies")
                      (session/write-cursor-permissions-for-session! s ["Write"])
                      (session/cleanup-session! s))]
      (try
        (.mkdirs (.getParentFile mcp))
        (shell/sh "git" "init" "-q" (str tmp)
                  :env (into {} (remove #(str/starts-with? (key %) "GIT_") (System/getenv))))
        (spit mcp original)
        (run-session!)
        (is (= original (slurp mcp)) "the project's exact bytes, not a reformatted copy")
        (.delete mcp)
        (run-session!)
        (is (not (.exists mcp)) "no file when the project had none")
        (finally
          (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} cleanup-cursor-permissions-deletes-generated-test
  (testing "cleanup deletes the file when miniforge created it (no prior file)"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir")
                       (str "cursor-perms-del-" (random-uuid)))
          cli (io/file tmp ".cursor" "cli.json")
          cleanup-fn @#'session/cleanup-cursor-permissions!]
      (try
        (.mkdirs tmp)
        (session/write-cursor-permissions! (str tmp) :implementer session/mcp-tools nil)
        (is (.exists cli))
        (cleanup-fn (str cli) nil)
        (is (not (.exists cli)) "generated file is deleted, leaving no stray config")
        (finally
          (doseq [f (reverse (file-seq tmp))] (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} cleanup-codex-config-test
  (testing "cleanup removes artifact block but preserves other config"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir")
                       (str "codex-test-" (random-uuid)))
          config-file (io/file tmp "config.toml")
          cleanup-fn  @#'session/cleanup-codex-mcp-config!]
      (try
        (.mkdirs tmp)
        ;; Write a config with an existing section + an artifact block
        (spit config-file (str "[some_other_section]\nkey = \"value\"\n\n"
                               "[mcp_servers.artifact]\n"
                               "command = \"bb\"\n"
                               "args = [\"miniforge\",\"mcp-serve\"]\n"))
        (is (str/includes? (slurp config-file) "[mcp_servers.artifact]"))
        ;; Cleanup should remove artifact block but preserve the rest
        (cleanup-fn (str config-file))
        (let [content (slurp config-file)]
          (is (not (str/includes? content "[mcp_servers.artifact]")))
          (is (str/includes? content "[some_other_section]")))
        (finally
          (doseq [f (reverse (file-seq tmp))]
            (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} cleanup-codex-config-removes-nested-artifact-tables-test
  (testing "cleanup removes nested artifact tool tables as part of the same subtree"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir")
                       (str "codex-nested-test-" (random-uuid)))
          config-file (io/file tmp "config.toml")
          cleanup-fn  @#'session/cleanup-codex-mcp-config!]
      (try
        (.mkdirs tmp)
        (spit config-file (str "sandbox_mode = \"workspace-write\"\n"
                               "\n"
                               "[mcp_servers.artifact]\n"
                               "command = \"bb\"\n"
                               "args = [\"miniforge\",\"mcp-serve\"]\n"
                               "\n"
                               "[mcp_servers.artifact.tools.context_read]\n"
                               "approval_mode = \"approve\"\n"
                               "\n"
                               "[sandbox_workspace_write]\n"
                               "network_access = true\n"))
        (cleanup-fn (str config-file))
        (let [content (slurp config-file)]
          (is (not (str/includes? content "[mcp_servers.artifact]")))
          (is (not (str/includes? content "[mcp_servers.artifact.tools.context_read]")))
          (is (str/includes? content "sandbox_mode = \"workspace-write\""))
          (is (str/includes? content "[sandbox_workspace_write]")))
        (finally
          (doseq [f (reverse (file-seq tmp))]
            (.delete ^java.io.File f)))))))

(deftest ^{:stratum 0} cleanup-cursor-config-test
  (testing "cleanup removes artifact entry but preserves other servers"
    (let [tmp (io/file (System/getProperty "java.io.tmpdir")
                       (str "cursor-test-" (random-uuid)))
          config-file (io/file tmp "mcp.json")
          cleanup-fn  @#'session/cleanup-cursor-mcp-config!]
      (try
        (.mkdirs tmp)
        ;; Write a JSON config with an existing server + artifact
        (spit config-file (json/generate-string
                            {"mcpServers" {"other" {"command" "other-cmd"}
                                           "artifact" {"command" "bb"
                                                       "args" ["miniforge" "mcp-serve"]}}}))
        (let [config (json/parse-string (slurp config-file))]
          (is (contains? (get config "mcpServers") "artifact")))
        ;; Cleanup should remove artifact but preserve other
        (cleanup-fn (str config-file))
        (let [config (json/parse-string (slurp config-file))]
          (is (not (contains? (get config "mcpServers") "artifact")))
          (is (= "other-cmd" (get-in config ["mcpServers" "other" "command"]))))
        (finally
          (doseq [f (reverse (file-seq tmp))]
            (.delete ^java.io.File f)))))))

;; Cleanup and macro tests
(deftest ^{:stratum 0} cleanup-session-test
  (testing "removes temp dir and all files"
    (let [s (session/create-session!)]
      (session/write-mcp-config! s)
      (spit (:artifact-path s) "{:test true}")
      (is (.exists (io/file (:dir s))))
      (is (.exists (io/file (:mcp-config-path s))))
      (is (.exists (io/file (:artifact-path s))))
      (session/cleanup-session! s)
      (is (not (.exists (io/file (:dir s))))))))

;------------------------------------------------------------------------------ Layer 3.6
;; Capsule session-outputs surfacing (Codex SPEC §7.4.2 recorded flows)
;;
;; Capsule sessions must surface :context-misses and :context-reads like host
;; sessions do. The reader batches artifact.edn + context-misses.edn +
;; context-reads.edn into ONE executor round-trip — these tests pin both the
;; parsing and the round-trip count.
(def ^{:stratum 0} ^:private capsule-boundary
  "The production boundary sentinel, resolved from artifact-session's
   private var so these tests always exercise the real split boundary
   (white-box access, same pattern as run-session in the capsule tests)."
  @(ns-resolve 'ai.miniforge.agent.artifact-session 'capsule-output-boundary))

(def ^{:stratum 0} ^:private answers-present-marker
  "The production answers-presence sentinel, resolved like
   capsule-boundary above."
  @(ns-resolve 'ai.miniforge.agent.artifact-session 'capsule-answers-present-marker))

(defn- ^{:stratum 0} outputs-read?
  "True when `cmd` is the batched session-outputs read (the only command
   that references the context files)."
  [cmd]
  (str/includes? cmd "context-misses.edn"))

(defn- ^{:stratum 0} context-miss-record
  "Fixture matching the real producer (`record-miss!` in the
   mcp-context-server context-cache): the base {:tool :tokens :timestamp}
   map merged with the tool params, which carry :path."
  [path]
  {:tool      "context_read"
   :tokens    120
   :timestamp "2026-08-02T12:00:00Z"
   :path      path})

(defn- ^{:stratum 0} context-read-record
  "Fixture matching the real producer (`record-read!` in the
   mcp-context-server context-cache): {:path :source :timestamp}, where
   :source is :cache | :filesystem | :refresh | :absent."
  [path source]
  {:path      path
   :source    source
   :timestamp "2026-08-02T12:00:00Z"})

(deftest ^{:stratum 0} with-readonly-session-test
  (testing "runs body-fn with a configured session and returns its result
            under :llm-result (no artifact-promotion map), for read-only agents"
    (let [ran (atom false)
          result (session/with-readonly-session
                  {}
                  (fn [s]
                    (reset! ran true)
                    (is (:mcp-config-path s) "session has an mcp-config path")
                    (is (:mcp-allowed-tools s) "session carries the MCP tool allowlist")
                    :review-result))]
      (is @ran "body-fn ran")
      (is (= :review-result (:llm-result result))
          "the body-fn value rides :llm-result, not a normalized artifact map")
      (is (nil? (:codex-answers result)))
      (is (= :absent (:codex-answer-log result))
          "no answers.edn written means the channel records :absent")))

  (testing "§7.7.2: answers.edn is read BEFORE cleanup deletes the session dir"
    (let [answers [{:peg-id "contract-verified-against-producer"
                    :answer "no" :timestamp "2026-10-03T00:00:00Z"}]
          result (session/with-readonly-session
                  {}
                  (fn [s]
                    (spit (str (:dir s) "/answers.edn") (pr-str answers))
                    :review-result))]
      (is (= answers (:codex-answers result))
          "a reviewer's recorded answers survive session cleanup")
      (is (= :recorded (:codex-answer-log result)))))

  (testing "§7.7.2 lost-vs-unanswered: a torn answers.edn marks :unreadable"
    (let [err (java.io.StringWriter.)
          result (binding [*err* err]
                   (session/with-readonly-session
                    {}
                    (fn [s]
                      (spit (str (:dir s) "/answers.edn") "{{{not edn")
                      :review-result)))]
      (is (nil? (:codex-answers result)))
      (is (= :unreadable (:codex-answer-log result))
          "a present-but-unparseable log is LOST observations, not absence"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} read-capsule-codex-answers-test
  ;; The lean answers-only reader for read-only capsule sessions
  ;; (with-readonly-session): one cat, one file, the §7.7.2 marker.
  (let [make-session (fn [stdout calls]
                       {:dir            "/workspace/.miniforge-session"
                        :workdir        "/workspace"
                        :executor       :fake-executor
                        :environment-id "env-1"
                        :exec!          (fn [_executor _env-id cmd _opts]
                                          (swap! calls conj cmd)
                                          {:data {:stdout stdout}})})
        answers [{:peg-id "contract-verified-against-producer"
                  :answer "yes" :timestamp "2026-10-03T00:00:00Z"}]]
    (testing "recorded answers come back with :recorded in one round-trip"
      (let [calls (atom [])
            r (session/read-capsule-codex-answers
               (make-session (str answers-present-marker "\n" (pr-str answers))
                             calls))]
        (is (= 1 (count @calls)))
        (is (str/includes? (first @calls) "answers.edn"))
        (is (= answers (:answers r)))
        (is (= :recorded (:answer-log r)))))
    (testing "no file (empty stdout, no presence marker) reads back :absent"
      (let [r (session/read-capsule-codex-answers (make-session "" (atom [])))]
        (is (nil? (:answers r)))
        (is (= :absent (:answer-log r)))))
    (testing "a torn log reads back :unreadable, not :absent"
      (let [err (java.io.StringWriter.)
            r (binding [*err* err]
                (session/read-capsule-codex-answers
                 (make-session (str answers-present-marker "\n{{{not edn")
                               (atom []))))]
        (is (nil? (:answers r)))
        (is (= :unreadable (:answer-log r)))))
    (testing "a present-but-EMPTY file (marker, no bytes) reads back :unreadable"
      (let [r (session/read-capsule-codex-answers
               (make-session answers-present-marker (atom [])))]
        (is (nil? (:answers r)))
        (is (= :unreadable (:answer-log r))
            "a write torn before any bytes landed is LOST, not absent")))))

(defn- ^{:stratum 1} code-artifact
  "Factory for code-artifact EDN maps written to a session's `:artifact-path`.
   Defaults exercise the parser's UUID/instant coercion paths; pass any
   subset of overrides to vary individual fields per test."
  [& {:as overrides}]
  (merge {:code/id           default-uuid-str
          :code/summary      "test artifact"
          :code/created-at   "2026-02-28T12:00:00Z"}
         overrides))

(defn- ^{:stratum 1} plan-artifact
  "Factory for plan-artifact EDN maps written to `.miniforge/plan.edn` in
   the worktree. Defaults yield an empty task vector; override `:plan/tasks`
   to exercise nested-vector UUID parsing."
  [& {:as overrides}]
  (merge {:plan/id    default-uuid-str
          :plan/name  "t"
          :plan/tasks []}
         overrides))

(deftest ^{:stratum 1} read-worktree-artifact-missing-file-test
  (testing "returns nil when .miniforge/<role>.edn is absent"
    (let [wt (make-worktree-with-plan nil)]
      (try
        (is (nil? (session/read-worktree-artifact wt :plan)))
        (finally
          (io/delete-file (io/file wt ".miniforge") true)
          (io/delete-file (io/file wt) true))))))

(deftest ^{:stratum 1} read-worktree-artifact-invalid-edn-test
  (testing "returns nil for unparseable file (no throw)"
    (let [wt (make-worktree-with-plan "{{{ not edn")]
      (try
        (is (nil? (session/read-worktree-artifact wt :plan)))
        (finally
          (io/delete-file (io/file wt ".miniforge" "plan.edn") true)
          (io/delete-file (io/file wt ".miniforge") true)
          (io/delete-file (io/file wt) true))))))

(deftest ^{:stratum 1} with-session-no-artifact-warn-suppressed-when-parse-failed-test
  (testing "no-artifact WARN is suppressed when worktree file exists but fails to parse"
    ;; If the agent wrote plan.edn but it contains malformed EDN, the parse
    ;; warning (:warn/worktree-artifact-parse) is the correct diagnostic.
    ;; :warn/no-artifact-found must NOT also fire — the file DID exist.
    (let [wt  (make-worktree-with-plan nil)
          err (java.io.StringWriter.)
          ctx {:execution/worktree-path wt}]
      (try
        (binding [*err* err]
          (session/with-session ctx (writing-plan "{{{invalid edn not parseable" :bad-edn)))
        (let [stderr (str err)]
          (is (str/includes? stderr "failed to parse worktree artifact")
              "parse WARN must still fire to alert on the malformed file")
          (is (not (str/includes? stderr "no artifact found after session"))
              "no-artifact WARN must be suppressed when the file existed — parse WARN covers it"))
        (finally
          (doseq [^java.io.File f (reverse (file-seq (io/file wt)))]
            (.delete f)))))))

(defn- ^{:stratum 1} capsule-outputs-stdout
  "Assemble the stdout the batched cat chain produces for the given
   misses/reads/artifact segments (chain order: the agent-authored
   artifact rides last so an embedded boundary cannot corrupt the
   server-written segments). Empty string = missing file (cat wrote
   nothing; the echoed boundary lines remain). A non-empty answers
   segment carries the production presence marker the chain's `test -f`
   echoes before the cat; pass `:torn-empty` as `answers` for a file
   that exists with no bytes (marker, no content). 3-arity keeps the
   older call sites readable: no recorded peg answers."
  ([misses reads artifact]
   (capsule-outputs-stdout misses reads "" artifact))
  ([misses reads answers artifact]
   (let [answers-segment (cond
                           (= :torn-empty answers) answers-present-marker
                           (seq answers) (str answers-present-marker "\n" answers)
                           :else "")]
     (str misses "\n" capsule-boundary "\n"
          reads "\n" capsule-boundary "\n"
          answers-segment "\n" capsule-boundary "\n"
          artifact "\n"))))

(defn- ^{:stratum 1} capsule-exec-stub
  "Executor stub for capsule-session tests. Returns `outputs-stdout` for the
   batched session-outputs read and empty stdout for everything else
   (mkdir, config writes, snapshot, role-file cats, cleanup). Records every
   command in `calls`."
  [calls outputs-stdout]
  (fn [_executor _env-id cmd _opts]
    (swap! calls conj cmd)
    {:ok? true :data {:exit-code 0 :stdout (if (outputs-read? cmd) outputs-stdout "")}}))

;------------------------------------------------------------------------------ Layer 2

;; Artifact reading tests
(deftest ^{:stratum 2} read-artifact-valid-edn-test
  (testing "reads and parses valid artifact EDN"
    (let [s (session/create-session!)
          artifact (code-artifact)]
      (try
        (spit (:artifact-path s) (pr-str artifact))
        (let [result (session/read-artifact s)]
          (is (map? result))
          (is (instance? java.util.UUID (:code/id result)))
          (is (= "test artifact" (:code/summary result)))
          (is (instance? java.util.Date (:code/created-at result))))
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 2} read-worktree-artifact-reads-plan-edn-test
  (testing "reads .miniforge/<role>.edn from the worktree"
    (let [wt (make-worktree-with-plan (pr-str (plan-artifact)))]
      (try
        (let [result (session/read-worktree-artifact wt :plan)]
          (is (map? result))
          (is (= "t" (:plan/name result)))
          (is (instance? java.util.UUID (:plan/id result))
              "UUID strings should be parsed through parse-uuid-strings"))
        (finally
          (io/delete-file (io/file wt ".miniforge" "plan.edn") true)
          (io/delete-file (io/file wt ".miniforge") true)
          (io/delete-file (io/file wt) true))))))

;------------------------------------------------------------------------------ Layer 2.5
;; UUID/instant parsing tests (via read-artifact round-trip)
(deftest ^{:stratum 2} parse-uuid-strings-test
  (testing "UUID string keys converted to java.util.UUID"
    (let [s (session/create-session!)
          artifact (code-artifact :code/summary "test")]
      (try
        (spit (:artifact-path s) (pr-str artifact))
        (let [result (session/read-artifact s)]
          (is (instance? java.util.UUID (:code/id result)))
          (is (= (java.util.UUID/fromString default-uuid-str) (:code/id result))))
        (finally
          (session/cleanup-session! s)))))

  (testing "created-at string converted to java.util.Date"
    (let [s (session/create-session!)
          artifact (code-artifact)]
      (try
        (spit (:artifact-path s) (pr-str artifact))
        (let [result (session/read-artifact s)]
          (is (instance? java.util.Date (:code/created-at result))))
        (finally
          (session/cleanup-session! s)))))

  (testing "non-UUID/instant values are preserved"
    (let [s (session/create-session!)
          artifact (code-artifact :code/summary "unchanged"
                                  :code/language "clojure")]
      (try
        (spit (:artifact-path s) (pr-str artifact))
        (let [result (session/read-artifact s)]
          (is (= "unchanged" (:code/summary result)))
          (is (= "clojure" (:code/language result))))
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 2} parse-uuid-strings-nested-vectors-test
  (testing "handles vector of maps with :task/id"
    (let [s (session/create-session!)
          uuid1 "550e8400-e29b-41d4-a716-446655440001"
          uuid2 "550e8400-e29b-41d4-a716-446655440002"
          artifact (plan-artifact
                    :plan/tasks [{:task/id uuid1
                                  :task/description "First task"}
                                 {:task/id uuid2
                                  :task/description "Second task"}])]
      (try
        (spit (:artifact-path s) (pr-str artifact))
        (let [result (session/read-artifact s)]
          (is (instance? java.util.UUID (:plan/id result)))
          (is (= 2 (count (:plan/tasks result))))
          (is (instance? java.util.UUID (:task/id (first (:plan/tasks result)))))
          (is (instance? java.util.UUID (:task/id (second (:plan/tasks result))))))
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 2} with-artifact-session-test
  (testing "returns {:llm-result ... :artifact ...} and cleans up"
    (let [captured-dir (atom nil)
          result (session/with-artifact-session [sess]
                   (reset! captured-dir (:dir sess))
                   ;; Simulate MCP server writing artifact
                   (spit (:artifact-path sess)
                          (pr-str (code-artifact :code/summary "from macro test")))
                   :body-return-value)]
      (is (= :body-return-value (:llm-result result)))
      (is (map? (:artifact result)))
      (is (instance? java.util.UUID (:code/id (:artifact result))))
      (is (= "from macro test" (:code/summary (:artifact result))))
      ;; Directory should be cleaned up
      (is (not (.exists (io/file @captured-dir))))))

  (testing "cleans up even on exception"
    (let [captured-dir (atom nil)]
      (try
        (session/with-artifact-session [sess]
          (reset! captured-dir (:dir sess))
          (throw (ex-info "test error" {})))
        (catch Exception _))
      (is (not (.exists (io/file @captured-dir))))))

  (testing "returns nil artifact when no file written"
    (let [result (session/with-artifact-session [_sess]
                   :no-artifact)]
      (is (= :no-artifact (:llm-result result)))
      (is (nil? (:artifact result)))))

  (testing "deprecated macro: does not emit WARN when no artifact is written"
    ;; `with-artifact-session` is a simplified legacy surface that bypasses
    ;; `run-session` and its WARN logic entirely. Document this explicitly so
    ;; callers know to migrate to `with-session` for the full WARN semantics.
    (let [err    (java.io.StringWriter.)
          result (binding [*err* err]
                   (session/with-artifact-session [_sess] :no-artifact))]
      (is (= :no-artifact (:llm-result result)))
      (is (nil? (:artifact result)))
      (is (not (str/includes? (str err) "WARN"))
          "with-artifact-session intentionally omits WARN — migrate to with-session"))))

;------------------------------------------------------------------------------ Layer 3.5
;; run-session WARN graduation tests (via with-session public surface)
;;
;; run-session is private; these tests drive it through with-session, which
;; is the public, production-path entry that selects host vs. capsule mode.
(deftest ^{:stratum 2} with-session-warn-when-both-sources-absent-test
  (testing "suppresses WARN when no explicit workdir was provided"
    ;; Without an explicit workdir, the worktree-artifact scan is intentionally
    ;; skipped. Its empty result should not be diagnosed as a failed artifact
    ;; submission.
    (let [err    (java.io.StringWriter.)
          result (binding [*err* err]
                   (session/with-session {} (constantly :no-submit)))]
      (is (= :no-submit (:llm-result result)))
      (is (nil? (:artifact result)))
      (is (not (str/includes? (str err) "WARN"))
          "run-session must not warn when the worktree scan was not engaged")
      (is (not (str/includes? (str err) "ERROR"))
          "ERROR must never be emitted from the artifact-session layer")))

  (testing "emits WARN when explicit workdir has neither MCP nor worktree artifact"
    ;; Both submission channels are empty after an explicit worktree scan -
    ;; this is the one case that should surface a WARN.
    (let [wt     (make-worktree-with-plan nil)
          err    (java.io.StringWriter.)
          ctx    {:execution/worktree-path wt}
          result (binding [*err* err]
                   (session/with-session ctx (constantly :no-submit)))]
      (try
        (is (= :no-submit (:llm-result result)))
        (is (nil? (:artifact result)))
        (is (empty? (:worktree-artifacts result)))
        (is (str/includes? (str err) "WARN")
            "run-session must warn when explicit workdir scan finds no artifact")
        (finally
          (doseq [^java.io.File f (reverse (file-seq (io/file wt)))]
            (io/delete-file f true))))))

  (testing "suppresses WARN when worktree artifact exists but MCP file is absent"
    ;; Container-promotion path: agent wrote .miniforge/plan.edn into the
    ;; worktree but did not call MCP submit_artifact. WARN must be suppressed
    ;; because the primary submission channel was satisfied.
    (let [wt     (make-worktree-with-plan nil)
          err    (java.io.StringWriter.)
          ctx    {:execution/worktree-path wt}
          result (binding [*err* err]
                   (session/with-session ctx (writing-plan (pr-str (plan-artifact)) :worktree-only)))]
      (try
        (is (= :worktree-only (:llm-result result)))
        (is (map? (get (:worktree-artifacts result) :plan))
            "worktree-artifacts must contain :plan when .miniforge/plan.edn exists")
        (is (not (str/includes? (str err) "WARN"))
            "WARN must be suppressed when a worktree artifact covers the missing MCP file")
        (finally
          (doseq [^java.io.File f (reverse (file-seq (io/file wt)))]
            (.delete f))))))

  (testing "suppresses WARN when MCP artifact is written (no worktree)"
    ;; Third combination: MCP submit_artifact was called → file present,
    ;; but no worktree-promotion path exists. WARN must NOT fire because the
    ;; primary submission channel (MCP) was satisfied.
    (let [err (java.io.StringWriter.)]
      (binding [*err* err]
        (session/with-session {}
          (fn [sess]
            (spit (:artifact-path sess) (pr-str (code-artifact)))
            :mcp-submitted)))
      (is (not (str/includes? (str err) "WARN"))
          "WARN must be suppressed when MCP artifact is present"))))

(deftest ^{:stratum 2} with-session-no-warn-when-mcp-artifact-present-test
  (testing "no WARN emitted when MCP artifact file is written"
    ;; Explicit cross-check: MCP artifact present, worktree absent.
    ;; Verifies the WARN gate checks mcp-artifact before firing.
    (let [err (java.io.StringWriter.)]
      (binding [*err* err]
        (session/with-session {}
          (fn [sess]
            (spit (:artifact-path sess) (pr-str (code-artifact)))
            :done)))
      (is (not (str/includes? (str err) "WARN"))
          "no WARN when MCP artifact is present and worktree is absent"))))

(deftest ^{:stratum 2} with-session-emits-mcp-skipped-info-when-worktree-only-test
  (testing "INFO message emitted when worktree artifact found but MCP not submitted"
    ;; Normal Write-based submission: agent wrote .miniforge/plan.edn, skipped
    ;; MCP submit_artifact. Should surface a diagnostic INFO (not a WARN) so
    ;; operators can confirm the worktree-promotion path was used.
    (let [wt  (make-worktree-with-plan nil)
          err (java.io.StringWriter.)
          ctx {:execution/worktree-path wt}]
      (try
        (binding [*err* err]
          (session/with-session ctx (writing-plan (pr-str (plan-artifact)) :worktree-only)))
        (let [stderr (str err)]
          (is (str/includes? stderr "MCP artifact not submitted")
              "INFO must note that MCP was skipped and worktree-promotion succeeded")
          (is (not (str/includes? stderr "WARN"))
              "INFO message must not be prefixed WARN — it is not a failure"))
        (finally
          (doseq [^java.io.File f (reverse (file-seq (io/file wt)))]
            (.delete f)))))))

(deftest ^{:stratum 2} read-capsule-session-outputs-test
  (testing "parses all three session files from a single executor round-trip"
    (let [calls   (atom [])
          stdout  (capsule-outputs-stdout
                   (pr-str [(context-miss-record "src/a.clj")])
                   (pr-str [(context-read-record "src/a.clj" :cache)])
                   (pr-str (code-artifact)))
          session {:dir            "/workspace/.miniforge-session"
                   :artifact-path  "/workspace/.miniforge-session/artifact.edn"
                   :workdir        "/workspace"
                   :executor       :fake-executor
                   :environment-id "env-1"
                   :exec!          (capsule-exec-stub calls stdout)}
          result  (session/read-capsule-session-outputs session)]
      (is (= 1 (count @calls))
          "all four files must ride one executor round-trip, not four")
      (is (str/includes? (first @calls) "artifact.edn"))
      (is (str/includes? (first @calls) "context-misses.edn"))
      (is (str/includes? (first @calls) "context-reads.edn"))
      (is (str/includes? (first @calls) "answers.edn"))
      (is (= (java.util.UUID/fromString default-uuid-str)
             (get-in result [:artifact :code/id]))
          "artifact segment must go through parse-uuid-strings like host mode")
      (is (= [(context-miss-record "src/a.clj")] (:context-misses result)))
      (is (= [(context-read-record "src/a.clj" :cache)] (:context-reads result)))))

  (testing "missing files yield nils, not errors"
    (let [calls   (atom [])
          session {:dir            "/workspace/.miniforge-session"
                   :artifact-path  "/workspace/.miniforge-session/artifact.edn"
                   :workdir        "/workspace"
                   :executor       :fake-executor
                   :environment-id "env-1"
                   :exec!          (capsule-exec-stub calls (capsule-outputs-stdout "" "" ""))}
          result  (session/read-capsule-session-outputs session)]
      (is (nil? (:artifact result)))
      (is (nil? (:context-misses result)))
      (is (nil? (:context-reads result)))
      (is (nil? (:codex-answers result)))
      (is (= :absent (:codex-answer-log result))
          "an empty answers segment is a server that recorded nothing")))

  (testing "recorded peg answers ride the same round-trip (§7.7.2)"
    (let [calls   (atom [])
          answers [{:peg-id "contract-verified-against-producer"
                    :answer "no" :timestamp "2026-10-03T00:00:00Z"}]
          stdout  (capsule-outputs-stdout
                   ""
                   (pr-str [(context-read-record "src/a.clj" :cache)])
                   (pr-str answers)
                   (pr-str (code-artifact)))
          session {:dir            "/workspace/.miniforge-session"
                   :artifact-path  "/workspace/.miniforge-session/artifact.edn"
                   :workdir        "/workspace"
                   :executor       :fake-executor
                   :environment-id "env-1"
                   :exec!          (capsule-exec-stub calls stdout)}
          result  (session/read-capsule-session-outputs session)]
      (is (= answers (:codex-answers result)))
      (is (= :recorded (:codex-answer-log result)))
      (is (= [(context-read-record "src/a.clj" :cache)] (:context-reads result))
          "the answers segment must not displace its neighbours")))

  (testing "§7.7.2 lost-vs-unanswered: a torn answers segment marks :unreadable"
    (let [calls   (atom [])
          stdout  (capsule-outputs-stdout
                   ""
                   ""
                   "[{:peg-id \"p\" :answer"
                   (pr-str (code-artifact)))
          session {:dir            "/workspace/.miniforge-session"
                   :artifact-path  "/workspace/.miniforge-session/artifact.edn"
                   :workdir        "/workspace"
                   :executor       :fake-executor
                   :environment-id "env-1"
                   :exec!          (capsule-exec-stub calls stdout)}
          err     (java.io.StringWriter.)
          result  (binding [*err* err]
                    (session/read-capsule-session-outputs session))]
      (is (nil? (:codex-answers result)))
      (is (= :unreadable (:codex-answer-log result))
          "a present-but-unparseable log is LOST observations, not absence")))

  (testing "§7.7.2: a present-but-EMPTY answers.edn (write torn before any
            bytes landed) marks :unreadable, not :absent"
    (let [calls   (atom [])
          stdout  (capsule-outputs-stdout "" "" :torn-empty
                                          (pr-str (code-artifact)))
          session {:dir            "/workspace/.miniforge-session"
                   :artifact-path  "/workspace/.miniforge-session/artifact.edn"
                   :workdir        "/workspace"
                   :executor       :fake-executor
                   :environment-id "env-1"
                   :exec!          (capsule-exec-stub calls stdout)}
          result  (session/read-capsule-session-outputs session)]
      (is (nil? (:codex-answers result)))
      (is (= :unreadable (:codex-answer-log result))
          "the presence marker separates torn-empty from missing")))

  (testing "§7.7.2: a TRUNCATED batched read (fewer boundary segments than
            expected) marks :unreadable — the channel state is unknown, which
            must not read as the agent declining to answer"
    (let [calls   (atom [])
          session {:dir            "/workspace/.miniforge-session"
                   :artifact-path  "/workspace/.miniforge-session/artifact.edn"
                   :workdir        "/workspace"
                   :executor       :fake-executor
                   :environment-id "env-1"
                   ;; stdout with NO boundary lines at all — a cut-off read
                   :exec!          (capsule-exec-stub calls "partial output")}
          result  (session/read-capsule-session-outputs session)]
      (is (nil? (:codex-answers result)))
      (is (= :unreadable (:codex-answer-log result))
          "a missing file still produces every echoed boundary; nil segment = torn output")))

  (testing "malformed segment emits parse WARN and yields nil for that file only"
    (let [calls   (atom [])
          stdout  (capsule-outputs-stdout
                   "{{{not edn"
                   (pr-str [(context-read-record "b.clj" :filesystem)])
                   "")
          session {:dir            "/workspace/.miniforge-session"
                   :artifact-path  "/workspace/.miniforge-session/artifact.edn"
                   :workdir        "/workspace"
                   :executor       :fake-executor
                   :environment-id "env-1"
                   :exec!          (capsule-exec-stub calls stdout)}
          err     (java.io.StringWriter.)
          result  (binding [*err* err]
                    (session/read-capsule-session-outputs session))]
      (is (nil? (:context-misses result)))
      (is (= [(context-read-record "b.clj" :filesystem)] (:context-reads result))
          "a malformed sibling segment must not poison the others")
      (is (str/includes? (str err) "WARN"))))

  (testing "artifact containing the boundary string parses intact"
    ;; The artifact segment is agent-authored and rides LAST in the cat
    ;; chain; the bounded split must keep an embedded boundary occurrence
    ;; inside that final segment instead of corrupting the split.
    (let [calls    (atom [])
          summary  (str "mentions " capsule-boundary " inline")
          stdout   (capsule-outputs-stdout
                    (pr-str [(context-miss-record "src/a.clj")])
                    ""
                    (pr-str (code-artifact :code/summary summary)))
          session  {:dir            "/workspace/.miniforge-session"
                    :artifact-path  "/workspace/.miniforge-session/artifact.edn"
                    :workdir        "/workspace"
                    :executor       :fake-executor
                    :environment-id "env-1"
                    :exec!          (capsule-exec-stub calls stdout)}
          result   (session/read-capsule-session-outputs session)]
      (is (= summary (get-in result [:artifact :code/summary]))
          "bounded split keeps the embedded boundary inside the final segment")
      (is (= [(context-miss-record "src/a.clj")] (:context-misses result))
          "server-written segments stay intact"))))

(deftest ^{:stratum 2} with-session-capsule-surfaces-context-files-test
  (testing "governed with-session returns :context-misses and :context-reads"
    ;; The regression this pins: capsule run-session used to gate both keys
    ;; on :host mode, silently dropping the recorded flows the MCP server
    ;; wrote inside the container.
    (let [calls  (atom [])
          stdout (capsule-outputs-stdout
                  (pr-str [(context-miss-record "src/x.clj")])
                  (pr-str [(context-read-record "src/x.clj" :absent)])
                  (pr-str (code-artifact)))
          ctx    (merge {:execution/mode           :governed
                         :execution/executor       :fake-executor
                         :execution/environment-id "env-1"
                         :execution/execute-fn     (capsule-exec-stub calls stdout)}
                        (support/session-files-context (atom [])))
          result (session/with-session ctx (constantly :llm-done))]
      (is (= :capsule (:session-mode result)))
      (is (= :llm-done (:llm-result result)))
      (is (= (java.util.UUID/fromString default-uuid-str)
             (get-in result [:artifact :code/id])))
      (is (= [(context-miss-record "src/x.clj")] (:context-misses result))
          "capsule sessions must surface context misses")
      (is (= [(context-read-record "src/x.clj" :absent)] (:context-reads result))
          "capsule sessions must surface recorded context reads (SPEC §7.4.2)")
      (is (= 1 (count (filter outputs-read? @calls)))
          "context files must not add executor round-trips beyond the batched read"))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (test/run-tests 'ai.miniforge.agent.artifact-session-test)
  :leave-this-here)
