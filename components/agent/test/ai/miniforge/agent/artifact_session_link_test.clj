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
(ns ai.miniforge.agent.artifact-session-link-test
  "An agent CLI config file reached through a symbolic link in the
   worktree is not written when the session starts, and is not restored,
   rewritten or deleted when it ends: each would follow the link out of
   the worktree. A restore, and every write of a config file, replaces
   the file, never writing through it, so a hard link there is never
   written through either, and keeps the file's mode. .cursor/cli.json's
   pre-session bytes are kept in memory, never in a file in the worktree.
   Cursor is not run when its role allowlist could not be installed where
   Cursor starts, or outside an artifact session, and the session
   directory is deleted without following links. Cleanup touches no
   config file when the config root itself was moved or swapped for a
   link after the session started."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.artifact-session.cli-config :as cli-config]
   [ai.miniforge.agent.curator.evidence :as evidence]
   [ai.miniforge.agent.implementer.session :as impl-session]
   [ai.miniforge.agent.messages :as msg]
   [ai.miniforge.agent.planner.session :as planner-session]
   [ai.miniforge.agent.releaser :as releaser]
   [ai.miniforge.agent.reviewer :as reviewer]
   [ai.miniforge.agent.reviewer.llm-response :as llm-response]
   [ai.miniforge.agent.reviewer.session :as reviewer-session]
   [ai.miniforge.agent.submission-recovery :as recovery]
   [ai.miniforge.agent.tester :as tester]
   [ai.miniforge.llm.interface :as llm]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} written
  "What the session wrote into .codex/config.toml."
  "[mcp_servers.artifact]\ncommand = \"mf\"\n")

(def ^{:stratum 0} rewritten
  "What the agent left there instead: it still holds the session's
   block, so the fallback cleanup would rewrite it."
  "model = \"x\"\n\n[mcp_servers.artifact]\ncommand = \"mf\"\n")

(defn- ^{:stratum 0} temp-dir
  "A new temp directory, as a string."
  [prefix]
  (str (fs/create-temp-dir {:prefix prefix})))

(defn- ^{:stratum 0} repo-dir
  "A new temp directory holding a git repository, as a string. Cursor's
   check refuses a config root that git cannot place in a repository."
  [prefix]
  (let [dir (str (fs/create-temp-dir {:prefix prefix}))]
    (assert (zero? (:exit (shell/sh "git" "init" "-q" dir :env (into {} (remove #(str/starts-with? (key %) "GIT_") (System/getenv))))))
            "git init failed")
    dir))

(defn- ^{:stratum 0} link!
  "Make `from` a symbolic link to `to`."
  [from to]
  (fs/create-dirs (fs/parent from))
  (fs/create-sym-link from to))

(defn- ^{:stratum 0} refusal-reason
  "Why `cursor-allowlist-refusal` refused, or nil when it did not."
  [refusal]
  (when (session/allowlist-refused? refusal)
    (get-in refusal [:anomaly :anomaly/data :reason])))

(deftest ^{:stratum 0} every-session-returns-the-refusal-test
  (testing "the implementer, planner, tester, releaser and submission retry return the refusal and never call the LLM"
    (let [refusal {:success false :error {:type "cursor-allowlist-refused"}}
          calls (atom 0)
          call! (fn [& _] (swap! calls inc))
          s (session/create-session! {})]
      (with-redefs [session/cursor-allowlist-refusal (constantly refusal)
                    llm/chat call!
                    llm/chat-stream call!]
        (is (= refusal (impl-session/invoke-implementer-session s nil "p" "s" {} {} nil nil nil)))
        (is (= refusal (planner-session/invoke-planner-session s nil "p" "s" {} {} nil nil)))
        (is (= refusal (#'tester/invoke-tester-session s nil "p" {} {} nil {})))
        (is (= refusal (#'releaser/invoke-releaser-session s nil "p" "s" {} {} nil)))
        (is (= refusal (:llm-result (recovery/run-recovery-session {:context {} :mcp-opts-fn (constantly {})})))))
      (is (zero? @calls)))))

(deftest ^{:stratum 0} every-session-checks-the-options-it-calls-with-test
  (testing "each session checks the same :workdir and :disallowed-tools it then calls the LLM with; every role but the releaser has disallowed tools"
    (let [seen (atom [])
          s (session/create-session! {})
          wd (str (fs/create-temp-dir {:prefix "launch-wd-"}))
          pick #(select-keys % [:workdir :disallowed-tools])]
      (with-redefs [session/cursor-allowlist-refusal (fn [_ _ opts] (swap! seen conj [:check (pick opts)]) nil)
                    llm/chat (fn [_ _ opts] (swap! seen conj [:llm (pick opts)]) {:success true :content ""})
                    llm/chat-stream (fn [_ _ _ opts] (swap! seen conj [:llm (pick opts)]) {:success true :content ""})]
        (doseq [[role run] {:implementer #(impl-session/invoke-implementer-session s nil "p" "s" {} {} nil nil wd)
                            :planner #(planner-session/invoke-planner-session s nil "p" "s" {} {} nil nil)
                            :tester #(#'tester/invoke-tester-session s nil "p" {} {} nil {})
                            :reviewer #(#'reviewer-session/invoke-reviewer-session s nil "p" nil {} nil 1)
                            :releaser #(#'releaser/invoke-releaser-session s nil "p" "s" {} {} nil)
                            :retry #(recovery/run-recovery-session
                                     {:context {} :mcp-opts-fn (constantly {:disallowed-tools ["Write"] :workdir wd})})}]
          (reset! seen [])
          (run)
          (let [[[check checked] [call called]] @seen]
            (is (= [:check :llm] [check call]) (str role))
            (is (= checked called) (str role))
            (when-not (= :releaser role)
              (is (seq (:disallowed-tools checked)) (str role " checks its disallowed tools")))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cleanup-through!
  "Clean up a session that wrote `file` (.codex/config.toml for `:codex`,
   .cursor/cli.json for `:perms`) in a temp worktree (pre-session bytes
   `original`) after the agent pointed it at a file outside holding
   `content`: by a link at the file (`:final`) or at its directory
   (`:parent`). Returns {:outside (that file now) :link? (the linked entry
   is still a link)}."
  [file where original content]
  (let [wt (temp-dir "link-wt-")
        out (temp-dir "link-out-")
        path (str (if (= :codex file)
                    (cli-config/codex-config-file wt)
                    (cli-config/cursor-permissions-file wt)))
        target (str (fs/path out (fs/file-name path)))
        entry (if (= :final where) path (str (fs/parent path)))]
    (spit target content)
    (link! entry (if (= :final where) target out))
    (is (nil? (session/cleanup-session! (assoc (session/create-session! {:workdir wt})
                                               :mcp-cleanup-files [path]
                                               :mcp-config-restore {path {:original (some-> original .getBytes)
                                                                          :written (.getBytes written)}}))))
    {:outside (slurp target) :link? (Files/isSymbolicLink (fs/path entry))}))

(deftest ^{:stratum 1} cli-json-cleanup-replaces-a-link-test
  (testing "cleanup-cursor-permissions! puts the bytes in a new file in place of a link, never through it"
    (let [out (str (fs/path (temp-dir "link-out-") "cli.json"))
          path (str (cli-config/cursor-permissions-file (temp-dir "link-wt-")))]
      (spit out "{}\n")
      (link! path out)
      (cli-config/cleanup-cursor-permissions! path (.getBytes "{\"user\": 1}\n"))
      (is (= "{}\n" (slurp out)))
      (is (= "{\"user\": 1}\n" (slurp path)))
      (is (not (Files/isSymbolicLink (fs/path path)))))))

(deftest ^{:stratum 1} session-keeps-cli-json-in-memory-test
  (testing "a session over an existing cli.json, with a role's rewrite: no copy in the worktree, and the bytes come back"
    (let [wt (repo-dir "link-wt-")
          cursor (str (fs/path wt ".cursor"))
          original "{\"permissions\": {\"allow\": [\"Shell(git)\"]}}\n"]
      (fs/create-dirs cursor)
      (spit (str (fs/path cursor "cli.json")) original)
      (let [s (-> (session/create-session! {:workdir wt}) session/write-mcp-config!)]
        (is (some? (session/write-cursor-permissions-for-session! s [:Write])) "the role's rewrite is written")
        (is (= #{"cli.json" "mcp.json"} (set (.list (io/file cursor)))))
        (session/cleanup-session! s))
      (is (= original (slurp (str (fs/path cursor "cli.json")))))
      (is (= ["cli.json"] (vec (.list (io/file cursor))))))))

(deftest ^{:stratum 1} hard-linked-configs-are-replaced-test
  (testing "each config file hard-linked to an outside file before the session, and again before cleanup: the outside files keep their bytes"
    (let [wt (temp-dir "link-wt-")
          out (temp-dir "link-out-")
          files {".codex/config.toml" rewritten
                 ".cursor/mcp.json" "{\"mcpServers\": {\"artifact\": {}, \"other\": {}}}\n"
                 ".cursor/cli.json" "{}\n"}
          target #(str (fs/path out (fs/file-name %)))
          link-all! #(doseq [[rel content] files
                             :let [path (fs/path wt rel)]]
                       (spit (target rel) content)
                       (fs/create-dirs (fs/parent path))
                       (fs/delete-if-exists path)
                       (Files/createLink path (fs/path (target rel))))
          outside #(into {} (for [rel (keys files)] [rel (slurp (target rel))]))]
      (link-all!)
      (let [s (-> (session/create-session! {:workdir wt}) session/write-mcp-config!)]
        (is (= files (outside)) "the session's writes")
        (link-all!)
        (session/cleanup-session! s))
      (is (= files (outside)) "the cleanup"))))

(deftest ^{:stratum 1} restore-replaces-a-link-test
  (testing "restore-config! puts the bytes in a new file in place of a link, never through it"
    (let [out (str (fs/path (temp-dir "link-out-") "config.toml"))
          path (str (cli-config/codex-config-file (temp-dir "link-wt-")))]
      (spit out written)
      (link! path out)
      (is (true? (cli-config/restore-config! path {:original (.getBytes "model = \"y\"\n")
                                                   :written (.getBytes written)})))
      (is (= written (slurp out)))
      (is (= "model = \"y\"\n" (slurp path)))
      (is (not (Files/isSymbolicLink (fs/path path)))))))

(deftest ^{:stratum 1} session-start-skips-linked-configs-test
  (testing "linked .codex and .cursor: none of their files is written, at the start or by a role's allowlist"
    (let [wt (temp-dir "link-wt-")
          out (temp-dir "link-out-")
          files {"config.toml" "model = \"x\"\n" "mcp.json" "{}\n" "cli.json" "{}\n"}]
      (doseq [[f content] files]
        (spit (str (fs/path out f)) content))
      (link! (str (fs/path wt ".codex")) out)
      (link! (str (fs/path wt ".cursor")) out)
      (let [s (-> (session/create-session! {:workdir wt}) session/write-mcp-config!)]
        (session/write-cursor-permissions-for-session! s [:Write])
        (is (= [] (:mcp-cleanup-files s)))
        (session/cleanup-session! s))
      (is (= files (into {} (map (fn [f] [f (slurp (str (fs/path out f)))])) (keys files)))))))

(deftest ^{:stratum 1} cursor-is-refused-without-its-allowlist-test
  (let [wt (repo-dir "link-wt-")
        perms (str (cli-config/cursor-permissions-file wt))
        out (str (fs/path (temp-dir "link-out-") "cli.json"))
        s (session/create-session! {:workdir wt})
        opts {:disallowed-tools [:Write] :workdir wt}
        cursor (llm/create-client {:backend :cursor})]
    (testing "no link, Cursor starting in the worktree: the allowlist is installed and Cursor may run"
      (is (nil? (session/cursor-allowlist-refusal s cursor opts)))
      (is (fs/regular-file? perms {:nofollow-links true})))
    (fs/delete perms)
    (spit out "{}\n")
    (link! perms out)
    (testing "cli.json linked outside: Cursor is refused, another backend is not, and the outside file is not written"
      (let [refusal (session/cursor-allowlist-refusal s cursor opts)]
        (is (= [:linked :conflict] [(refusal-reason refusal) (get-in refusal [:anomaly :anomaly/type])]))
        (is (= perms (get-in refusal [:anomaly :anomaly/data :path])) "names the linked file"))
      (is (nil? (session/cursor-allowlist-refusal s (llm/create-client {:backend :claude}) opts)))
      (is (= "{}\n" (slurp out))))))

(deftest ^{:stratum 1} cursor-is-refused-in-a-capsule-test
  (testing "given a capsule session → Cursor is refused as unenforced, with the catalog's message; another backend is not"
    (let [s (session/create-capsule-session! ::executor "env-1" "/workspace"
                                             (constantly {:data {:stdout "" :exit-code 0}}))
          refusal (session/cursor-allowlist-refusal s (llm/create-client {:backend :cursor}) {:workdir "/workspace"})
          message (get-in refusal [:error :message])]
      (is (= :capsule-unenforced (refusal-reason refusal)))
      (is (= [:unsupported (msg/t :artifact-session/cursor-allowlist-capsule-unenforced)]
             [(get-in refusal [:anomaly :anomaly/type]) message]))
      ;; A key missing from the catalog translates to its own name.
      (is (not= (name :artifact-session/cursor-allowlist-capsule-unenforced) message) "the catalog holds the message")
      (is (= :capsule-unenforced (refusal-reason (session/cursor-allowlist-refusal s (llm/create-client {:backend :cursor}) {})))
          "with no host workdir, the capsule reason still comes first")
      (is (nil? (session/cursor-allowlist-refusal s (llm/create-client {:backend :claude}) {:workdir "/workspace"}))))))

(deftest ^{:stratum 1} cursor-is-refused-where-its-allowlist-is-not-test
  (let [wt (repo-dir "launch-wt-")
        other (temp-dir "launch-other-")
        via (str (fs/path (temp-dir "launch-via-") "wt"))
        s (session/create-session! {:workdir wt})
        cursor (llm/create-client {:backend :cursor})]
    (link! via wt)
    (testing "Cursor starting outside the config root is refused; the same directory through a link is not"
      (let [refusal (session/cursor-allowlist-refusal s cursor {:workdir other})]
        (is (= [:elsewhere :conflict] [(refusal-reason refusal) (get-in refusal [:anomaly :anomaly/type])]))
        (is (= (str (cli-config/cursor-permissions-file (str (fs/canonicalize other))))
               (get-in refusal [:anomaly :anomaly/data :path]))
            "names the file Cursor would read")
        (is (str/includes? (get-in refusal [:error :message]) (str "start in " (fs/canonicalize other) ","))
            "the message names where Cursor would start")
        (is (str/includes? (get-in refusal [:error :message]) (str (fs/canonicalize wt)))
            "and where the allowlist is"))
      (let [refusal (session/cursor-allowlist-refusal s cursor {})]
        (is (= [:no-workdir :conflict] [(refusal-reason refusal) (get-in refusal [:anomaly :anomaly/type])])
            "no :workdir is refused")
        (is (str/includes? (get-in refusal [:error :message]) (str "confirm that is " (fs/canonicalize wt) ","))
            "the message names the session's config root"))
      (is (nil? (session/cursor-allowlist-refusal s cursor {:workdir via})))
      (is (nil? (session/cursor-allowlist-refusal (assoc s :config-root via) cursor {:workdir wt}))))
    (testing "no :workdir is refused even when the config root is the JVM's working directory, which the CLI inherits"
      (with-redefs [session/write-cursor-permissions-for-session! (constantly "installed")]
        (let [cwd (System/getProperty "user.dir")
              at-cwd {:config-root cwd :mcp-allowed-tools []}]
          (is (= :no-workdir (refusal-reason (session/cursor-allowlist-refusal at-cwd cursor {}))))
          (is (nil? (session/cursor-allowlist-refusal at-cwd cursor {:workdir cwd})) "the same directory, passed"))))
    (testing "no session or no config root: Cursor is refused, nothing is written, and Claude is not refused"
      (is (= :missing (refusal-reason (session/cursor-allowlist-refusal nil cursor {:workdir wt}))))
      (is (= :conflict (get-in (session/cursor-allowlist-refusal nil cursor {:workdir wt}) [:anomaly :anomaly/type]))
          "a host refusal keeps its anomaly type")
      (is (nil? (session/write-cursor-permissions-for-session! {:mcp-allowed-tools []} [:Write])))
      (is (= :missing (refusal-reason (session/cursor-allowlist-refusal {:mcp-allowed-tools []} cursor {}))))
      (is (nil? (session/cursor-allowlist-refusal nil (llm/create-client {:backend :claude}) {}))))))

(deftest ^{:stratum 1} a-session-without-a-worktree-never-runs-cursor-test
  (testing "no explicit worktree: the allowlist is in the session dir, Cursor would start in the cwd, whose cli.json is a link"
    (let [cwd (temp-dir "launch-cwd-")
          out (str (fs/path (temp-dir "launch-out-") "cli.json"))
          calls (atom 0)
          call! (fn [& _] (swap! calls inc))
          ;; create-session! {} sets :workdir to the JVM's cwd; `cwd` stands for it.
          s (-> (session/create-session! {}) session/write-mcp-config! (assoc :workdir cwd))]
      (spit out "{}\n")
      (link! (str (cli-config/cursor-permissions-file cwd)) out)
      (with-redefs [llm/chat call! llm/chat-stream call!]
        (is (= :elsewhere (refusal-reason (#'reviewer-session/invoke-reviewer-session
                                           s (llm/create-client {:backend :cursor}) "p" nil {} nil 1)))))
      (session/cleanup-session! s)
      (is (zero? @calls))
      (is (= "{}\n" (slurp out))))))

(deftest ^{:stratum 1} the-releaser-never-runs-cursor-through-a-linked-allowlist-test
  (testing "the releaser's session, whose cli.json links outside: the refusal for both of its LLM calls, none made, the outside file unchanged"
    (let [wt (temp-dir "release-wt-")
          out (str (fs/path (temp-dir "release-out-") "cli.json"))
          calls (atom 0)
          call! (fn [& _] (swap! calls inc))
          s (session/create-session! {:workdir wt})
          cursor (llm/create-client {:backend :cursor})]
      (spit out "{}\n")
      (link! (str (cli-config/cursor-permissions-file wt)) out)
      (with-redefs [llm/chat call! llm/chat-stream call!]
        (doseq [on-chunk [nil (fn [_])]]
          (is (= :linked (refusal-reason (#'releaser/invoke-releaser-session s cursor "p" "s" {} {} on-chunk))))))
      (session/cleanup-session! s)
      (is (zero? @calls))
      (is (= "{}\n" (slurp out))))))

(deftest ^{:stratum 1} calls-outside-a-session-never-run-cursor-test
  (testing "the enumeration retries and the curator's report return no Cursor result and never call the LLM"
    (let [calls (atom 0)
          ;; A well-formed answer, so that a call that did run would return a result.
          call! (fn [& _] (swap! calls inc)
                  {:success true :content "```clojure\n{:review/decision :approved :review/summary \"ok\" :review/issues []}\n```"})
          cursor (llm/create-client {:backend :cursor})]
      (with-redefs [llm/chat call! llm/chat-stream call!]
        (is (= :missing (refusal-reason (#'reviewer/invoke-enumeration-retry-session cursor "p" nil "s" nil))))
        (is (zero? @calls) "split retry")
        (is (nil? (:parsed-content (llm-response/recover-review-enumeration cursor {} nil "p" "prior"))))
        (is (zero? @calls) "single retry")
        (is (nil? (#'evidence/try-llm-chat cursor "s" "p")))
        (is (zero? @calls) "curator")))))

(deftest ^{:stratum 1} default-session-teardown-keeps-a-linked-directory-test
  (testing "no workdir, .codex replaced with a link to an outside directory: the outside file survives teardown"
    (let [out (temp-dir "link-out-")
          s (-> (session/create-session! {}) session/write-mcp-config!)
          codex (fs/path (:dir s) ".codex")]
      (spit (str (fs/path out "keep.txt")) "keep\n")
      (fs/delete-tree codex)
      (fs/create-sym-link codex out)
      (session/cleanup-session! s)
      (is (= "keep\n" (slurp (str (fs/path out "keep.txt")))))
      (is (not (fs/exists? (:dir s) {:nofollow-links true}))))))

(deftest ^{:stratum 1} cleanup-leaves-a-moved-config-root-alone-test
  (testing "a default session's root swapped for a link to a directory with a regular .cursor/cli.json: the file is kept and the refusal returned"
    (let [out (temp-dir "link-out-")
          outside (str (cli-config/cursor-permissions-file out))
          s (-> (session/create-session! {}) session/write-mcp-config!)
          root (:config-root s)]
      (fs/create-dirs (fs/parent outside))
      (spit outside "{\"user\": 1}\n")
      (fs/move root (str root "-moved"))
      (link! root out)
      (let [result (session/cleanup-session! s)]
        (is (= "{\"user\": 1}\n" (slurp outside)))
        (is (= :conflict (:anomaly/type result)))
        (is (= root (get-in result [:anomaly/data :config-root]))))
      (is (not (fs/exists? root {:nofollow-links true})) "the link is deleted, not followed")))
  (doseq [[root opts write?] [["a default session's root" {} true] ["a worktree" {:workdir (temp-dir "link-wt-")} true]
                              ["a default session's root, with no config file written," {} false]]]
    (testing (str root " replaced by another directory at the same path, with its own .cursor/cli.json: the file is kept")
      (let [s (cond-> (session/create-session! opts) write? session/write-mcp-config!)
            perms (str (cli-config/cursor-permissions-file (:config-root s)))]
        (fs/move (:config-root s) (str (:config-root s) "-moved"))
        (fs/create-dirs (fs/parent perms))
        (spit perms "{\"user\": 1}\n")
        (is (= (when write? :conflict) (:anomaly/type (session/cleanup-session! s))))
        (is (= "{\"user\": 1}\n" (slurp perms))))))
  (testing "a worktree given through a link when the session starts: cleanup removes the files it wrote"
    (let [wt (temp-dir "link-wt-")
          via (str (fs/path (temp-dir "link-via-") "wt"))
          perms (cli-config/cursor-permissions-file wt)]
      (link! via wt)
      (let [s (-> (session/create-session! {:workdir via}) session/write-mcp-config!)]
        (is (fs/exists? perms))
        (is (nil? (session/cleanup-session! s))))
      (is (not (fs/exists? perms)))))
  (testing "a session with no recorded root: nothing is touched"
    (let [s (-> (session/create-session! {:workdir (temp-dir "link-wt-")}) session/write-mcp-config!)
          perms (cli-config/cursor-permissions-file (:config-root s))]
      (is (= :conflict (:anomaly/type (session/cleanup-session! (dissoc s :config-root-id)))))
      (is (fs/exists? perms)))))

(deftest ^{:stratum 1} a-config-file-keeps-its-mode-test
  (doseq [mode ["rwxr-xr-x" "rw-r-----"]]
    (testing (str mode ": the same mode after the session's write and after the restore")
      (let [wt (temp-dir "link-wt-")
            path (fs/path wt ".codex" "config.toml")
            mode-now #(fs/posix->str (fs/posix-file-permissions path))]
        (fs/create-dirs (fs/parent path))
        (spit (str path) "model = \"x\"\n")
        (fs/set-posix-file-permissions path mode)
        (let [s (-> (session/create-session! {:workdir wt}) session/write-mcp-config!)]
          (is (not= "model = \"x\"\n" (slurp (str path))) "the session wrote it")
          (is (= mode (mode-now)) "after the write")
          (session/cleanup-session! s))
        (is (= "model = \"x\"\n" (slurp (str path))))
        (is (= mode (mode-now)) "after the restore")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} cleanup-leaves-linked-configs-test
  (doseq [file [:codex :perms]
          where [:final :parent]]
    (testing (str (name file) ", a link at the " (name where) " entry: the outside file keeps its bytes and the link stays")
      (testing "where the restore would run"
        (is (= {:outside written :link? true} (cleanup-through! file where "model = \"y\"\n" written))))
      (testing "where the fallback cleanup would run"
        (is (= {:outside rewritten :link? true} (cleanup-through! file where nil rewritten)))))))
