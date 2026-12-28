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
   written through either, and keeps the file's mode. The session directory
   is deleted without following links. Cleanup touches no config file when
   the config root itself was moved or swapped for a link after the session
   started. A role's LLM call starts the CLI in the task worktree."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.artifact-session.cli-config :as cli-config]
   [ai.miniforge.agent.implementer.session :as impl-session]
   [ai.miniforge.agent.planner.session :as planner-session]
   [ai.miniforge.agent.releaser :as releaser]
   [ai.miniforge.agent.reviewer.session :as reviewer-session]
   [ai.miniforge.agent.submission-recovery :as recovery]
   [ai.miniforge.agent.tester :as tester]
   [ai.miniforge.llm.interface :as llm]
   [babashka.fs :as fs]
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

(defn- ^{:stratum 0} link!
  "Make `from` a symbolic link to `to`."
  [from to]
  (fs/create-dirs (fs/parent from))
  (fs/create-sym-link from to))

(deftest ^{:stratum 0} roles-call-the-llm-in-the-worktree-with-disallowed-tools-test
  (testing "each role calls the LLM once, with disallowed tools and, but for the releaser, the task worktree as :workdir"
    (let [seen (atom [])
          wd (temp-dir "launch-wd-")
          s (session/create-session! {:workdir wd})]
      (with-redefs [llm/chat (fn [_ _ opts] (swap! seen conj opts) {:success true :content ""})
                    llm/chat-stream (fn [_ _ _ opts] (swap! seen conj opts) {:success true :content ""})]
        (doseq [[role run] {:implementer #(impl-session/invoke-implementer-session s nil "p" "s" {} {} nil nil wd)
                            :planner #(planner-session/invoke-planner-session s nil "p" "s" {} {} nil nil)
                            :tester #(#'tester/invoke-tester-session s nil "p" {} {} nil {})
                            :reviewer #(#'reviewer-session/invoke-reviewer-session s nil "p" nil {} nil 1)
                            :releaser #(#'releaser/invoke-releaser-session s nil "p" "s" {} {} nil)
                            :retry #(recovery/run-recovery-session
                                     {:context {} :mcp-opts-fn (constantly {:disallowed-tools ["Write"] :workdir wd})})}]
          (reset! seen [])
          (run)
          (is (= 1 (count @seen)) (str role))
          ;; The releaser passes no :workdir.
          (when-not (= :releaser role)
            (is (= wd (:workdir (first @seen))) (str role)))
          (is (seq (:disallowed-tools (first @seen))) (str role)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cleanup-through!
  "Clean up a session that wrote .codex/config.toml in a temp worktree
   (pre-session bytes `original`) after the agent pointed it at a file
   outside holding `content`: by a link at the file (`:final`) or at its
   directory (`:parent`). Returns {:outside (that file now) :link? (the
   linked entry is still a link)}."
  [where original content]
  (let [wt (temp-dir "link-wt-")
        out (temp-dir "link-out-")
        path (str (cli-config/codex-config-file wt))
        target (str (fs/path out (fs/file-name path)))
        entry (if (= :final where) path (str (fs/parent path)))]
    (spit target content)
    (link! entry (if (= :final where) target out))
    (is (nil? (session/cleanup-session! (assoc (session/create-session! {:workdir wt})
                                               :mcp-cleanup-files [path]
                                               :mcp-config-restore {path {:original (some-> original .getBytes)
                                                                          :written (.getBytes written)}}))))
    {:outside (slurp target) :link? (Files/isSymbolicLink (fs/path entry))}))

(deftest ^{:stratum 1} hard-linked-config-is-replaced-test
  (testing "a config file hard-linked to an outside file before the session, and again before cleanup: the outside file keeps its bytes"
    (let [path (fs/path (cli-config/codex-config-file (temp-dir "link-wt-")))
          out (fs/path (temp-dir "link-out-") "config.toml")
          hard-link! (fn []
                       (spit (str out) rewritten)
                       (fs/create-dirs (fs/parent path))
                       (fs/delete-if-exists path)
                       (Files/createLink path out))]
      (hard-link!)
      (let [s (-> (session/create-session! {:workdir (str (fs/parent (fs/parent path)))}) session/write-mcp-config!)]
        (is (= rewritten (slurp (str out))) "the session's write")
        (hard-link!)
        (session/cleanup-session! s))
      (is (= rewritten (slurp (str out))) "the cleanup"))))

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

(deftest ^{:stratum 1} session-start-skips-a-linked-config-test
  (testing "a linked .codex: the file it leads to is not written"
    (let [wt (temp-dir "link-wt-")
          out (temp-dir "link-out-")
          outside (str (fs/path out "config.toml"))]
      (spit outside "model = \"x\"\n")
      (link! (str (fs/path wt ".codex")) out)
      (let [s (-> (session/create-session! {:workdir wt}) session/write-mcp-config!)]
        (is (= [] (:mcp-cleanup-files s)))
        (session/cleanup-session! s))
      (is (= "model = \"x\"\n" (slurp outside))))))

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
  (testing "a default session's root swapped for a link to a directory with a regular .codex/config.toml: the file is kept and the refusal returned"
    (let [out (temp-dir "link-out-")
          outside (str (cli-config/codex-config-file out))
          s (-> (session/create-session! {}) session/write-mcp-config!)
          root (:config-root s)]
      (fs/create-dirs (fs/parent outside))
      (spit outside "model = \"y\"\n")
      (fs/move root (str root "-moved"))
      (link! root out)
      (let [result (session/cleanup-session! s)]
        (is (= "model = \"y\"\n" (slurp outside)))
        (is (= :conflict (:anomaly/type result)))
        (is (= root (get-in result [:anomaly/data :config-root]))))
      (is (not (fs/exists? root {:nofollow-links true})) "the link is deleted, not followed")))
  (doseq [[root opts write?] [["a default session's root" {} true] ["a worktree" {:workdir (temp-dir "link-wt-")} true]
                              ["a default session's root, with no config file written," {} false]]]
    (testing (str root " replaced by another directory at the same path, with its own .codex/config.toml: the file is kept")
      (let [s (cond-> (session/create-session! opts) write? session/write-mcp-config!)
            config-file (str (cli-config/codex-config-file (:config-root s)))]
        (fs/move (:config-root s) (str (:config-root s) "-moved"))
        (fs/create-dirs (fs/parent config-file))
        (spit config-file "model = \"y\"\n")
        (is (= (when write? :conflict) (:anomaly/type (session/cleanup-session! s))))
        (is (= "model = \"y\"\n" (slurp config-file))))))
  (testing "a worktree given through a link when the session starts: cleanup removes the files it wrote"
    (let [wt (temp-dir "link-wt-")
          via (str (fs/path (temp-dir "link-via-") "wt"))
          config-file (cli-config/codex-config-file wt)]
      (link! via wt)
      (let [s (-> (session/create-session! {:workdir via}) session/write-mcp-config!)]
        (is (fs/exists? config-file))
        (is (nil? (session/cleanup-session! s))))
      (is (not (fs/exists? config-file)))))
  (testing "a session with no recorded root: nothing is touched"
    (let [s (-> (session/create-session! {:workdir (temp-dir "link-wt-")}) session/write-mcp-config!)
          config-file (cli-config/codex-config-file (:config-root s))]
      (is (= :conflict (:anomaly/type (session/cleanup-session! (dissoc s :config-root-id)))))
      (is (fs/exists? config-file)))))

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
  (doseq [where [:final :parent]]
    (testing (str "a link at the " (name where) " entry: the outside file keeps its bytes and the link stays")
      (testing "where the restore would run"
        (is (= {:outside written :link? true} (cleanup-through! where "model = \"y\"\n" written))))
      (testing "where the fallback cleanup would run"
        (is (= {:outside rewritten :link? true} (cleanup-through! where nil rewritten)))))))
