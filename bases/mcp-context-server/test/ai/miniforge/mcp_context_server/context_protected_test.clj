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
(ns ai.miniforge.mcp-context-server.context-protected-test
  "context_write and context_edit refuse git metadata and the config files
   the tool policy protects, by any name that reaches them, and still write
   the files beside them."
  (:require [ai.miniforge.git-env.interface :as git-env]
            [ai.miniforge.mcp-context-server.context-cache :as cache]
            [ai.miniforge.mcp-context-server.context-cache.git-dirs :as git-dirs]
            [ai.miniforge.mcp-context-server.context-protected-fixtures
             :refer [content context-write exited? file git! link! no-attributes refused? release-fifo! serve!
                     with-repository]]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is testing use-fixtures]])
  (:import (java.nio.file Files)))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-git-metadata-and-managed-config-are-refused
  (doseq [path [".git/config" ".git/hooks/pre-commit" ".GIT/hooks/pre-commit" "sub/.git/config" ".git"
                "src/../.git/hooks/pre-commit"
                ".cursor/cli.json" ".cursor/mcp.json" ".Cursor/CLI.json" ".claude/settings.json"
                ".claude/settings.local.json" ".mcp.json" ".codex/config.toml" ".opencode/opencode.json"
                "opencode.jsonc" ".miniforge-session/claude-settings.json"]]
    (testing (str "given " path " → refused, and nothing written")
      (let [before (content path)]
        (is (refused? (context-write path)))
        (is (refused? (context-write (str (file "repo" path)))) "by its absolute path")
        (is (= before (content path)))))))

(deftest ^{:stratum 0} test-context-edit-is-refused-too
  (io/make-parents (file "repo" ".cursor" "cli.json"))
  (doseq [path [".git/config" ".cursor/cli.json"]]
    (testing (str "given an edit of " path " → refused, and the file unchanged")
      (spit (file "repo" path) "one place")
      (is (refused? (cache/handle-context-edit {"path" path "old_string" "one" "new_string" "a"})))
      (is (= "one place" (slurp (file "repo" path)))))))

(deftest ^{:stratum 0} test-the-files-beside-them-are-still-written
  (doseq [path ["src/a.clj" ".gitignore" ".github/workflows/ci.yml" ".cursor/rules/style.mdc"
                ".claude/skills/x/SKILL.md" ".miniforge/plan.edn" "docs/git/config" "packages/a/.mcp.json"]]
    (testing (str "given " path " → written")
      (is (not (:isError (context-write path))))
      (is (= "planted" (slurp (file "repo" path)))))))

(deftest ^{:stratum 0} test-links-to-them-are-refused
  (testing "given a link to a git hook that does not exist yet → refused, and no hook made"
    (link! "tools/hook" "../.git/hooks/pre-commit")
    (is (refused? (context-write "tools/hook")))
    (is (not (.exists (file "repo" ".git/hooks/pre-commit")))))
  (testing "given a link to .git → refused below it"
    (link! "meta" ".git")
    (is (refused? (context-write "meta/config"))))
  (testing "given a config file that is a link, dangling → its target is refused by its own name"
    (link! ".mcp.json" "cfg/mcp.json")
    (is (refused? (context-write "cfg/mcp.json")))
    (is (refused? (context-write ".mcp.json"))))
  (testing "given a linked config directory → the config file in it is refused, the others are not"
    (.mkdirs (file "repo" "shared"))
    (link! ".claude" "shared")
    (is (refused? (context-write "shared/settings.local.json")))
    (is (refused? (context-write "shared/SETTINGS.json")) "by another letter case, before it exists")
    (is (not (:isError (context-write "shared/notes.md")))))
  (testing "given links below the session directory, a loop among them → a file one leads to is refused"
    (link! ".miniforge-session/sub/loop" "..")
    (link! ".miniforge-session/sub/more" (str (file "repo" "kept")))
    (link! "kept/settings.json" "../cfg/session.json")
    (is (refused? (context-write "cfg/session.json")))
    (is (refused? (context-write "kept/other.json")))
    (is (not (:isError (context-write "cfg/notes.md")))))
  (testing "given one that leads to a config directory of another kind → a link in there is followed too"
    (link! ".cursor/notes.json" "../cfg/noted.json")
    (is (not (:isError (context-write "cfg/noted.json"))) "not protected as .cursor/notes.json")
    (link! ".miniforge-session/cursor" "../.cursor")
    (is (refused? (context-write "cfg/noted.json"))))
  (testing "given one that leads where a config file's name does → a link in there is followed too"
    (link! "opencode.json" "both")
    (link! "both/s.json" "../cfg/both.json")
    (link! ".miniforge-session/both" "../both")
    (is (refused? (context-write "cfg/both.json"))))
  (testing "given one out of the worktree → a link there that leads back in is followed too"
    (.mkdirs (file "away"))
    (Files/createSymbolicLink (.toPath (file "away" "s.json")) (.toPath (file "repo" "cfg/back.json")) (no-attributes))
    (link! ".miniforge-session/away" (str (file "away")))
    (is (refused? (context-write "cfg/back.json"))))
  (testing "given a worktree, or a directory in the session's, that cannot be listed → a link in it still counts"
    (doseq [[dir link] [["." ".Cursor/mcp.json"] [".miniforge-session/unlisted" ".miniforge-session/unlisted/s.json"]]]
      (let [unlisted (file "repo" dir)]
        (link! link (str (file "repo" "cfg/hidden.json")))
        (.setReadable unlisted false false)
        (is (refused? (context-write "cfg/hidden.json")) dir)
        (.setReadable unlisted true)
        (Files/delete (.toPath (file "repo" link))))))
  (testing "given a tree too large to read there → every write is refused"
    (run! #(.mkdirs (file "large" (str %))) (range 1001))
    (link! ".miniforge-session/large" (str (file "large")))
    (is (refused? (context-write "cfg/notes.md")))
    (Files/delete (.toPath (file "repo" ".miniforge-session/large"))))
  (testing "given a dangling link out of the worktree → refused, and nothing made there"
    (link! "out.txt" (str (file "outside.txt")))
    (is (refused? (context-write "out.txt")))
    (is (not (.exists (file "outside.txt"))))))

(deftest ^{:stratum 0} test-a-config-file-by-another-letter-case-is-refused
  ;; This test and the next each have their own repository. On a case-insensitive file system .cursor/CLI.json
  ;; and .Cursor/cli.json name one file, as OpenCode.json and opencode.json do, so a second link! would throw.
  (testing "given a config file by another letter case that is a link → its target is refused"
    (doseq [[alias target] [[".cursor/CLI.json" "cfg/cli.json"] ["OpenCode.json" "cfg/opencode.json"]]]
      (link! alias (str (file "repo" target)))
      (is (refused? (context-write target)) alias))
    (is (not (:isError (context-write "cfg/notes.md"))) "a file beside their targets is still written")))

(deftest ^{:stratum 0} test-a-config-directory-by-another-letter-case-is-refused
  (testing "given a config directory by another letter case, or one that is a dangling link → its config file is refused"
    (link! ".Cursor/cli.json" "../cfg/cursor-cli.json")
    (.mkdirs (file "repo" ".cursor")) ; beside .Cursor where case tells names apart; the same directory elsewhere
    (is (refused? (context-write "cfg/cursor-cli.json")))
    (link! ".codex" "made-later")
    (is (refused? (context-write "made-later/config.toml")))
    (is (not (:isError (context-write "made-later/notes.md")))))
  (testing "given a link by the same name in each, where case tells the directories apart → both targets are refused"
    (when-not (Files/isSameFile (.toPath (file "repo" ".cursor")) (.toPath (file "repo" ".Cursor")))
      (link! ".cursor/CLI.json" "../cfg/cli.json")
      (is (refused? (context-write "cfg/cli.json")))
      (is (refused? (context-write "cfg/cursor-cli.json"))))))

(deftest ^{:stratum 0} test-metadata-git-keeps-elsewhere-is-refused
  (testing "given core.hooksPath in the worktree → a hook there is refused"
    (git! (file "repo") "config" "core.hooksPath" "tools/hooks")
    (is (refused? (context-write "tools/hooks/pre-push"))))
  (testing "given core.hooksPath naming a dangling link → a hook in the directory it leads to is refused, and not made"
    (git! (file "repo") "config" "core.hooksPath" "tools/linked")
    (link! "tools/linked" "../shared-hooks")
    (is (refused? (context-write "shared-hooks/pre-commit")))
    (is (not (.exists (file "repo" "shared-hooks")))))
  (testing "given a git dir by another name → refused"
    (.mkdirs (file "other"))
    (git! (file "other") "init" "-q" "--separate-git-dir" (str (file "other" "metadata")))
    (serve! (file "other"))
    (is (refused? (context-write "metadata/config")))
    (is (not (:isError (context-write "src/a.clj")))))
  (testing "given a repository git cannot read → every write is refused"
    (.mkdirs (file "broken"))
    (spit (file "broken" ".git") "gitdir: /nowhere\n")
    (serve! (file "broken"))
    (is (refused? (context-write "src/a.clj"))))
  (testing "given a config git waits on with no end → the write is refused at the deadline"
    (.mkdirs (file "stuck"))
    (git! (file "stuck") "init" "-q")
    (shell/sh "mkfifo" (str (file "stuck" ".git" "fifo")))
    (git! (file "stuck") "config" "include.path" "fifo")
    (serve! (file "stuck"))
    (let [start-git @#'git-dirs/start-git
          gits      (atom [])]
      (with-redefs-fn {#'git-dirs/git-deadline-ms 300
                       #'git-dirs/start-git       (fn [builder]
                                                    (let [git (start-git builder)]
                                                      (swap! gits conj git)
                                                      git))}
        #(let [write (future (context-write "src/a.clj"))]
           (try
             (let [in-time (deref write 5000 ::late)
                   ended?  (every? (fn [git] (exited? git 2000)) @gits)]
               (is (seq @gits) "the write started git")
               (is (not= ::late in-time) "within 5 s of a 300 ms deadline")
               (is (refused? in-time))
               (is ended? "git has exited within 2 s of the write returning"))
             (finally
               (try
                 ;; A git with no deadline, or one left running, still waits on the FIFO: free it, so it exits by itself.
                 (release-fifo! (file "stuck" ".git" "fifo") write @gits)
                 ;; If the FIFO tries run out, interrupt the write, so git-lines kills its git.
                 (finally (future-cancel write)))))))))
  (testing "given a .git that is a link to nothing → every write is refused"
    (.mkdirs (file "dangling"))
    (Files/createSymbolicLink (.toPath (file "dangling" ".git")) (.toPath (io/file "metadata")) (no-attributes))
    (serve! (file "dangling"))
    (is (refused? (context-write "metadata/config")))
    (is (refused? (context-write "src/a.clj"))))
  (testing "given one in a directory of another repository, which git answers for → where it leads is refused"
    (.mkdirs (file "repo" "nested"))
    (link! "nested/.git" "metadata")
    (serve! (file "repo" "nested"))
    (is (refused? (context-write "metadata/config")))
    (is (not (:isError (context-write "src/a.clj")))))
  (testing "given a repository nested in the worktree, its git dir by another name → refused, by a link too"
    (.mkdirs (file "repo" "inner"))
    (git! (file "repo" "inner") "init" "-q" "--separate-git-dir" (str (file "repo" "inner" "meta")))
    (serve! (file "repo"))
    (link! "config.txt" (str (file "repo" "inner" "meta" "config")))
    (doseq [path ["inner/meta/config" "inner/meta/hooks/pre-commit" "config.txt"]]
      (is (refused? (context-write path)) path))
    (is (not (:isError (context-write "inner/src/a.clj")))))
  (testing "given a nested .git that is a link to nothing → where it leads is refused"
    (link! "later/.git" "meta")
    (is (refused? (context-write "later/meta/config"))))
  (testing "given one that leads elsewhere, or none → the write that would complete a git dir is refused"
    (link! "outer/.git" "../metadata")
    (doseq [[dir parts completing] [["metadata" ["config" "HEAD" "objects/a"] "refs/a"]
                                    ["bare" ["refs/a" "objects/a"] "HEAD"]
                                    ["hooked" ["hooks/pre-commit" "refs/a"] "objects/a"]
                                    ["linked-meta" ["HEAD"] "commondir"]]]
      (is (not-any? #(:isError (context-write (str dir "/" %))) parts) dir)
      (is (refused? (context-write (str dir "/" completing))) dir)))
  (testing "given git dir entries that are links to nothing → they count, so config beside them is refused"
    (link! "waiting/refs" "objects")
    (is (not (:isError (context-write "waiting/HEAD"))))
    (is (refused? (context-write "waiting/objects/a")))
    (link! "apart/objects" "../object-data")
    (is (not-any? #(:isError (context-write (str "apart/" %))) ["HEAD" "notes.md"]))
    (is (refused? (context-write "apart/refs/a")))
    (link! "apart/refs" "../ref-data")
    (is (refused? (context-write "apart/config"))))
  (testing "given a nested repository whose common dir has no HEAD → its config and hooks are refused"
    (run! #(.mkdirs (file "repo" "common" %)) ["objects" "refs"])
    (doseq [path ["common/config" "common/hooks/pre-commit" "common/refs/heads/main"]]
      (is (refused? (context-write path)) path))
    (run! #(.mkdirs (file "repo" "tagged" %)) ["objects/ab" "refs/tags"])
    (doseq [path ["tagged/refs/tags/v1" "tagged/packed-refs" "tagged/objects/ab/c"]]
      (is (refused? (context-write path)) path)))
  (testing "given ordinary directories named objects and refs → files in them are written"
    (is (not-any? #(:isError (context-write %)) ["src/objects/a.clj" "src/refs/b.clj" "src/refs/b.clj"])))
  (testing "given a linked worktree → its files are written, its .git is not"
    (git! (file "repo") "commit" "-q" "--allow-empty" "-m" "seed")
    (git! (file "repo") "worktree" "add" "-q" (str (file "linked")))
    (serve! (file "linked"))
    (is (not (:isError (context-write "src/a.clj"))))
    (is (refused? (context-write ".git")))))

(deftest ^{:stratum 0} test-git-env-s-list-is-dropped-from-git-s-environment
  (testing "given a builder environment that sets every name in git-env's list → only the other variables remain"
    (let [others {"PATH" "/usr/bin" "GIT_CONFIG_GLOBAL" "/dev/null" "GIT_SSH_COMMAND" "ssh"}
          listed (zipmap git-env/repository-env-vars (repeat "/elsewhere"))
          env    (java.util.HashMap. ^java.util.Map (merge listed others))]
      (is (= others (into {} (#'git-dirs/drop-repository-env! env)))))))

(deftest ^{:stratum 0} test-each-write-check-s-git-drops-git-env-s-list
  (testing "given a write the server checks with git → git's environment goes through drop-repository-env!"
    (let [calls (atom 0)
          drop! @#'git-dirs/drop-repository-env!]
      (with-redefs-fn {#'git-dirs/drop-repository-env! (fn [env] (swap! calls inc) (drop! env))}
        #(is (not (:isError (context-write "src/a.clj")))))
      (is (pos? @calls)))))

(use-fixtures :each with-repository)

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.mcp-context-server.context-protected-test)
  :leave-this-here)
