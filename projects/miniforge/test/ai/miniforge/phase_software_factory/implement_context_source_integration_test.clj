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
(ns ai.miniforge.phase-software-factory.implement-context-source-integration-test
  "Where a governed implement takes its context pack from, with a real
   host git repository as the placeholder worktree and a fake capsule exec
   that answers status and runs every other command, `git
   hash-object` and the capsule reader's script included, with `sh -c` in
   a temporary capsule checkout. The component test stubs the host's git,
   the capsule's hashes and the reader; this one runs them."
  (:require
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.release-executor.interface :as release-executor]
   [ai.miniforge.release-executor.shell :as release-shell]
   [ai.miniforge.repo-index.scanner-git :as scanner-git]
   [ai.miniforge.workflow.interface.checkout :as checkout]
   [ai.miniforge.workflow.isolation-support :as isolation])
  (:import
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private task-a-sha
  "The commit of the parent task's branch the capsule was cloned at."
  (apply str (repeat 40 "a")))

(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "context-source" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} git!
  "git with ARGS in DIR, with `release-executor/local-git-env`: a git hook
   that runs the test exports GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE,
   and a git that inherits them acts on the hook's repository. Each
   repository is made with `init --template=`, so no template is copied:
   a developer's init.templateDir can hold a link, and deleting the tree
   (`isolation/delete-tree!`, which deletes a link as a link) never
   reaches its target."
  [dir & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-c" "core.hooksPath=/dev/null"
                                      "-c" "user.name=Test" "-c" "user.email=test@example.com"
                                      "-c" "commit.gpgsign=false" "-c" "init.defaultBranch=main"
                                      (concat args [:dir dir :env (release-executor/local-git-env)]))]
    (when-not (zero? exit) (throw (ex-info err {:args args})))
    (str/trim out)))

(defn- ^{:stratum 0} capsule
  "A fake capsule exec at commit `head` whose git status reads clean and
   whose index probe counts no flag (`impl-context/hidden-count-command`
   prints 0), as a checkout filter can leave it whatever its files hold.
   Any other command, `git hash-object` included, and
   every command for a nil `head`, runs with `sh -c` in the opts' workdir,
   as the OCI and Kubernetes executors run it in a capsule, without a git
   hook's GIT_DIR, which no capsule has. It answers as
   `dag-executor/execute!` does: an ok result with the exit code and
   output."
  [head]
  (fn [_executor _env-id command {:keys [workdir]}]
    (cond
      (and head (str/includes? command "'status'"))
      {:ok? true :data {:exit-code 0 :stdout (str "# branch.oid " head "\n# branch.head main\n")}}
      (and head (str/includes? command "'ls-files'"))
      {:ok? true :data {:exit-code 0 :stdout "0\n"}}
      :else
      (let [{:keys [exit out]} (shell/sh "sh" "-c" command
                                         :dir workdir :env (release-executor/local-git-env))]
        {:ok? true :data {:exit-code exit :stdout out}}))))

(defn- ^{:stratum 0} capsule-on-path
  "A fake capsule exec whose every command runs with `sh -c` in `dir`, as
   `capsule`'s does, with PATH set to `path`."
  [dir path]
  {:executor ::capsule
   :env-id   "capsule-env"
   :workdir  dir
   :execute-fn (fn [_executor _env-id command {:keys [workdir]}]
                 (let [{:keys [exit out]} (shell/sh "/bin/sh" "-c" command :dir workdir
                                                    :env (assoc (release-executor/local-git-env) "PATH" path))]
                   {:ok? true :data {:exit-code exit :stdout out}}))})

(defn- ^{:stratum 0} git-wrapper!
  "Write `bin`/git, a script that runs `script`, then the git on the test's
   PATH with the same arguments."
  [bin script]
  (let [real-git (str/trim (:out (shell/sh "sh" "-c" "command -v git")))
        wrapper  (io/file bin "git")]
    (spit wrapper (str "#!/bin/sh\n" script "exec '" real-git "' \"$@\"\n"))
    (.setExecutable wrapper true)))

(defn- ^{:stratum 0} hidden-count
  "What the capsule's index probe prints in `target`'s checkout."
  [target]
  (impl-context/capsule-git target nil (impl-context/hidden-count-command (impl-context/git-command checkout/index-args))))

(defn- ^{:stratum 0} link?
  "True when PATH is a symbolic link."
  [path]
  (Files/isSymbolicLink (.toPath (io/file path))))

(defn- ^{:stratum 0} governed-ctx
  [worktree-path capsule-workdir execute-fn]
  {:execution/id (random-uuid)
   :execution/mode :governed
   :execution/environment-id "capsule-env"
   :execution/executor ::capsule
   :execution/execute-fn execute-fn
   :execution/capsule-workdir capsule-workdir
   :execution/worktree-path worktree-path
   :execution/input {:description "Change a" :title "Change a" :intent "testing"
                     :context {:files-in-scope ["src/a.clj"]}}
   :execution/metrics {:tokens 0 :duration-ms 0}})

(defn- ^{:stratum 0} build-task
  "build-implement-task over `ctx`, recording whether the real host pack
   was built."
  [ctx]
  (let [built? (atom false)
        build! impl-context/build-context-pack]
    (with-redefs [impl-context/build-context-pack (fn [& args] (reset! built? true) (apply build! args))]
      (assoc (implement/build-implement-task ctx) :host-pack-built? @built?))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} edit-keeping-stat!
  "Give FILE under DIR, a repository, other bytes of the same size and
   its modification time back, after an index refresh recorded that time
   and a second boundary passed, and return its text. Only its ctime then
   shows the edit, and git may compare only whole seconds of that."
  [dir file]
  (let [f     (io/file dir file)
        text  (slurp f)
        mtime (- (System/currentTimeMillis) 100000)]
    (.setLastModified f mtime)
    (git! dir "update-index" "-q" "--refresh")
    (Thread/sleep (- 1001 (mod (System/currentTimeMillis) 1000)))
    (spit f (str/replace text #"." "x"))
    (.setLastModified f mtime)
    text))

(defn- ^{:stratum 1} with-host-worktree
  "Call `f` with {:path :sha :capsule-dir} of a git repository holding one
   commit of src/a.clj and src/b.clj, and a capsule checkout holding the
   same bytes, and delete both after."
  [f]
  (let [dir         (temp-dir)
        capsule-dir (temp-dir)]
    (try
      (doseq [root [dir capsule-dir] [file text] {"a.clj" "(ns a)" "b.clj" "(ns b)"}]
        (io/make-parents (io/file root "src" file))
        (spit (io/file root "src" file) text))
      (git! dir "init" "-q" "--template=")
      (git! dir "add" ".")
      (git! dir "commit" "-q" "-m" "host")
      (f {:path dir :sha (git! dir "rev-parse" "HEAD") :capsule-dir capsule-dir})
      (finally
        (isolation/delete-tree! dir)
        (isolation/delete-tree! capsule-dir)))))

(deftest ^{:stratum 1} test-a-capsule-s-config-and-index-flags-do-not-hide-a-change
  (let [dir (temp-dir)]
    (try
      (io/make-parents (io/file dir "src" "a.clj"))
      (spit (io/file dir "src" "a.clj") "(ns a)")
      (git! dir "init" "-q" "--template=")
      (git! dir "add" ".")
      (git! dir "commit" "-q" "-m" "capsule")
      (let [target {:execute-fn (capsule nil) :executor ::capsule :env-id "capsule-env" :workdir dir}]
        (testing "given a clean capsule checkout → its commit"
          (is (= (git! dir "rev-parse" "HEAD") (impl-context/capsule-head target nil))))
        (testing "given status.showUntrackedFiles=no and an untracked file → no commit"
          (git! dir "config" "status.showUntrackedFiles" "no")
          (spit (io/file dir "new.clj") "(ns new)")
          (is (nil? (impl-context/capsule-head target nil)))
          (io/delete-file (io/file dir "new.clj")))
        (testing "given a tracked file marked skip-worktree and changed, which status
                  does not list → no commit"
          (git! dir "update-index" "--skip-worktree" "src/a.clj")
          (spit (io/file dir "src" "a.clj") "(ns a) ;; changed")
          (is (nil? (impl-context/capsule-head target nil)))))
      (finally
        (isolation/delete-tree! dir)))))

(deftest ^{:stratum 1} test-the-capsule-counts-its-index-and-a-count-it-cannot-make-gives-no-commit
  (let [dir     (temp-dir)
        failing (temp-dir)
        plain   (temp-dir)
        broken  (temp-dir)
        path    (System/getenv "PATH")]
    (try
      (io/make-parents (io/file dir "src" "a.clj"))
      (doseq [file ["a" "b"]] (spit (io/file dir "src" (str file ".clj")) (str "(ns " file ")")))
      (git! dir "init" "-q" "--template=")
      (git! dir "add" ".")
      (git! dir "commit" "-q" "-m" "capsule")
      (git-wrapper! failing "case \" $* \" in *' ls-files '*) echo 'H src/a.clj'; exit 1;; esac\n")
      (git-wrapper! plain "")
      (spit (io/file broken "grep") "#!/bin/sh\necho 0\nexit 2\n")
      (.setExecutable (io/file broken "grep") true)
      (testing "given a clean checkout → the index probe prints 0, not the listing, and the commit"
        (is (= "0" (hidden-count (capsule-on-path dir path))))
        (is (= (git! dir "rev-parse" "HEAD") (impl-context/capsule-head (capsule-on-path dir (str plain ":" path)) nil))))
      (testing "given a git that lists part of the index and then fails → no commit"
        (is (nil? (impl-context/capsule-head (capsule-on-path dir (str failing ":" path)) nil))))
      (testing "given a capsule with no grep → no commit"
        (is (nil? (impl-context/capsule-head (capsule-on-path dir plain) nil))))
      (testing "given a grep that prints a count and then fails → no commit"
        (is (nil? (impl-context/capsule-head (capsule-on-path dir (str broken ":" path)) nil))))
      (testing "given one entry marked skip-worktree and one assume-unchanged → the probe prints 2"
        (git! dir "update-index" "--skip-worktree" "src/a.clj")
        (git! dir "update-index" "--assume-unchanged" "src/b.clj")
        (is (= "2" (hidden-count (capsule-on-path dir path)))))
      (finally
        (run! isolation/delete-tree! [dir failing plain broken])))))

(deftest ^{:stratum 1} test-a-core-worktree-elsewhere-does-not-hide-a-change
  (let [dir   (temp-dir)
        clean (temp-dir)]
    (try
      (doseq [root [dir clean]]
        (io/make-parents (io/file root "src" "a.clj"))
        (spit (io/file root "src" "a.clj") "(ns a)"))
      (git! dir "init" "-q" "--template=")
      (git! dir "add" ".")
      (git! dir "commit" "-q" "-m" "checkout")
      (git! dir "config" "core.worktree" clean)
      (spit (io/file dir "src" "a.clj") "(ns a) ;; changed")
      (testing "given core.worktree naming a clean copy of the commit, and a change in the
                checkout itself → the capsule's probe gives no commit"
        (is (nil? (impl-context/capsule-head {:execute-fn (capsule nil) :executor ::capsule
                                              :env-id "capsule-env" :workdir dir} nil))))
      (testing "given the same in a host worktree → no commit"
        (is (nil? (impl-context/host-head dir nil))))
      (finally
        (isolation/delete-tree! dir)
        (isolation/delete-tree! clean)))))

(deftest ^{:stratum 1} test-a-capsule-probe-runs-no-index-hook
  (let [dir    (temp-dir)
        hooks  (temp-dir)
        marker (io/file hooks "ran")
        hook   (io/file hooks "post-index-change")]
    (try
      (io/make-parents (io/file dir "src" "a.clj"))
      (spit (io/file dir "src" "a.clj") "(ns a)")
      (git! dir "init" "-q" "--template=")
      (git! dir "add" ".")
      (git! dir "commit" "-q" "-m" "capsule")
      (git! dir "config" "core.hooksPath" hooks)
      (spit hook (str "#!/bin/sh\ntouch '" marker "'\n"))
      (.setExecutable hook true)
      ;; An mtime the index did not record: status refreshes the entry.
      (.setLastModified (io/file dir "src" "a.clj") (- (System/currentTimeMillis) 100000))
      (testing "given a capsule checkout whose index status would refresh, with a
                post-index-change hook → its commit, and the hook does not run"
        (is (= (git! dir "rev-parse" "HEAD")
               (impl-context/capsule-head {:execute-fn (capsule nil) :executor ::capsule
                                           :env-id "capsule-env" :workdir dir} nil)))
        (is (not (.exists marker))))
      (finally
        (isolation/delete-tree! dir)
        (isolation/delete-tree! hooks)))))

(defn- ^{:stratum 1} with-hidden-submodule-edit
  "Call `f` with the path of a repository whose submodule `sub` holds
   sub.clj marked assume-unchanged and changed, which status does not
   list, and delete both repositories after."
  [f]
  (let [sub (temp-dir)
        dir (temp-dir)]
    (try
      (spit (io/file sub "sub.clj") "(ns sub)")
      (git! sub "init" "-q" "--template=")
      (git! sub "add" ".")
      (git! sub "commit" "-q" "-m" "sub")
      (git! dir "init" "-q" "--template=")
      (git! dir "-c" "protocol.file.allow=always" "submodule" "add" "-q" sub "sub")
      (git! dir "commit" "-q" "-m" "super")
      (git! (str dir "/sub") "update-index" "--assume-unchanged" "sub.clj")
      (spit (io/file dir "sub" "sub.clj") "(ns sub) ;; changed")
      (f dir)
      (finally
        (isolation/delete-tree! dir)
        (isolation/delete-tree! sub)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-hidden-edit-in-a-capsule-s-submodule-gives-no-commit
  (testing "given a capsule checkout whose submodule has a file marked
            assume-unchanged and changed → no commit"
    (with-hidden-submodule-edit
      (fn [dir]
        (is (nil? (impl-context/capsule-head {:execute-fn (capsule nil) :executor ::capsule
                                              :env-id "capsule-env" :workdir dir}
                                             nil)))))))

(deftest ^{:stratum 2} test-a-hidden-edit-in-a-host-submodule-gives-no-commit
  (testing "given a host worktree whose submodule has a file marked
            assume-unchanged and changed → no commit"
    (with-hidden-submodule-edit
      (fn [dir] (is (nil? (impl-context/host-head dir nil)))))))

(deftest ^{:stratum 2} test-the-fixture-copies-no-template-and-deletes-a-link-as-a-link
  (let [root     (temp-dir)
        outside  (io/file root "outside")
        kept     (io/file outside "kept.clj")
        template (io/file root "template")
        config   (io/file root "gitconfig")
        env      (release-executor/local-git-env)
        seen     (atom nil)
        link!    #(Files/createSymbolicLink (.toPath (io/file %1)) (.toPath outside) (make-array FileAttribute 0))]
    (try
      (.mkdirs outside)
      (.mkdirs template)
      (spit kept "(ns kept)")
      (link! (io/file template "hooks"))
      (spit config (str "[init]\n\ttemplateDir = " template "\n"))
      (with-redefs [release-executor/local-git-env (constantly (assoc env "GIT_CONFIG_GLOBAL" (str config)))]
        (with-host-worktree
          (fn [{:keys [path capsule-dir]}]
            (link! (io/file capsule-dir "outside"))
            (reset! seen {:path path :capsule-dir capsule-dir
                          :hooks-link? (link? (io/file path ".git" "hooks"))}))))
      (testing "given a global init.templateDir whose hooks is a link → the repository holds no link"
        (is (false? (:hooks-link? @seen))))
      (testing "given a link in the capsule checkout to a directory outside it →
                the link and both trees are deleted, and the file out there is kept"
        (is (.exists kept))
        (is (not (Files/exists (.toPath (io/file (:capsule-dir @seen) "outside"))
                               (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))))
        (is (not (.exists (io/file (:path @seen)))))
        (is (not (.exists (io/file (:capsule-dir @seen))))))
      (finally
        (isolation/delete-tree! root)))))

(deftest ^{:stratum 2} test-a-replacement-ref-changes-nothing-the-pack-reads
  (with-host-worktree
    (fn [{:keys [path sha capsule-dir]}]
      (let [b         (io/file path "src" "b.clj")
            own-tree  (git! path "rev-parse" (str sha "^{tree}"))
            other     (do (spit b "(ns b) ;; other")
                          (git! path "add" "src/b.clj")
                          (git! path "commit-tree" "-m" "other" (git! path "write-tree")))
            read-tree (fn [extra-env]
                        (str/trim (:out (shell/sh "git" "rev-parse" "HEAD^{tree}" :dir path
                                                  :env (merge (release-executor/local-git-env) extra-env)))))
            used      (fn []
                        (let [{:keys [task context-source host-pack-built?]}
                              (build-task (governed-ctx path capsule-dir (capsule sha)))]
                          [context-source host-pack-built? (some? (:task/repo-map task))]))]
        (git! path "reset" "-q")
        (spit b "(ns b)")
        (testing "given a replacement ref under refs/replace/ that gives the checked-out commit
                  another tree → the host pack, of the commit's own tree"
          (git! path "replace" sha other)
          (is (not= own-tree (read-tree {})) "a git without --no-replace-objects reads the replacement")
          (is (= sha (impl-context/host-head path nil)))
          (is (= [:worktree true true] (used)))
          (git! path "replace" "-d" sha))
        (testing "given an inherited GIT_REPLACE_REF_BASE naming another namespace that holds
                  such a ref → the host pack, of the commit's own tree"
          (git! path "update-ref" (str "refs/other/" sha) other)
          (is (not= own-tree (read-tree {"GIT_REPLACE_REF_BASE" "refs/other/"}))
              "a git that inherits it reads the replacement")
          (let [env (assoc (into {} (System/getenv)) "GIT_REPLACE_REF_BASE" "refs/other/")]
            (with-redefs [release-shell/parent-env (constantly env)
                          scanner-git/process-env  (constantly env)]
              (is (= sha (impl-context/host-head path nil)))
              (is (= [:worktree true true] (used))))))))))

(deftest ^{:stratum 2} test-a-link-kept-as-a-plain-file-gives-no-commit
  (with-host-worktree
    (fn [{:keys [path]}]
      (let [link (io/file path "src" "link.clj")]
        (Files/createSymbolicLink (.toPath link) (.toPath (io/file "a.clj")) (make-array FileAttribute 0))
        (git! path "add" "src/link.clj")
        (git! path "commit" "-q" "-m" "link")
        (testing "given a tracked link on disk → its commit"
          (is (= (git! path "rev-parse" "HEAD") (impl-context/host-head path nil))))
        (testing "given core.symlinks=false and the link checked out as a plain file
                  holding its target → none"
          (git! path "config" "core.symlinks" "false")
          (Files/delete (.toPath link))
          (spit link "a.clj")
          (is (nil? (impl-context/host-head path nil))))))))

(deftest ^{:stratum 2} test-the-host-worktree-s-commit-is-read-from-git
  (with-host-worktree
    (fn [{:keys [path sha]}]
      (testing "given a repository → its checked-out commit"
        (is (= sha (impl-context/host-head path nil))))
      (testing "given an untracked file, which the pack never reads → its commit still"
        (spit (io/file path "notes.txt") "scratch")
        (is (= sha (impl-context/host-head path nil))))
      (testing "given core.fileMode=false and a tracked file's executable bit
                changed → none, and its commit again once the bit is back"
        (git! path "config" "core.fileMode" "false")
        (.setExecutable (io/file path "src" "b.clj") true)
        (is (nil? (impl-context/host-head path nil)))
        (.setExecutable (io/file path "src" "b.clj") false)
        (is (= sha (impl-context/host-head path nil))))
      (testing "given core.trustctime=false or core.checkStat=minimal and an edit that
                keeps the file's size and modification time → none, and its commit
                again once undone"
        (doseq [[k v] [["core.trustctime" "false"] ["core.checkStat" "minimal"]]]
          (git! path "config" k v)
          (let [text (edit-keeping-stat! path "src/b.clj")]
            (is (nil? (impl-context/host-head path nil)) k)
            (spit (io/file path "src" "b.clj") text))
          (git! path "config" "--unset" k)
          (is (= sha (impl-context/host-head path nil)) k)))
      (testing "given a tracked file changed after checkout → none"
        (spit (io/file path "src" "b.clj") "(ns b) ;; changed")
        (is (nil? (impl-context/host-head path nil))))
      (testing "given a tracked file marked assume-unchanged and changed, which
                status does not list → none"
        (git! path "checkout" "--" "src/b.clj")
        (git! path "update-index" "--assume-unchanged" "src/a.clj")
        (spit (io/file path "src" "a.clj") "(ns a) ;; changed")
        (is (nil? (impl-context/host-head path nil))))
      (testing "given a directory that is not a repository → none"
        (let [dir (temp-dir)]
          (try (is (nil? (impl-context/host-head dir nil)))
               (finally (isolation/delete-tree! dir)))))
      (testing "given a repository with no commit, whose status names the
                commit `(initial)` → none"
        (let [dir (temp-dir)]
          (try (git! dir "init" "-q" "--template=")
               (is (nil? (impl-context/host-head dir nil)))
               (finally (isolation/delete-tree! dir))))))))

(deftest ^{:stratum 2} test-a-governed-chain-gets-the-host-pack-only-at-the-capsule-s-bytes
  (with-host-worktree
    (fn [{:keys [path sha capsule-dir]}]
      (let [ctx #(governed-ctx path capsule-dir (capsule %))]
        (testing "given a placeholder at the capsule's commit and the same bytes on
                  both sides → the host pack's repository map"
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx sha))]
            (is (= :worktree context-source))
            (is host-pack-built?)
            (is (some? (:task/repo-map task)))))
        (testing "given the capsule's file changed while its git still reads clean at
                  that commit → the pack is built and not used, and the file is named"
          (spit (io/file capsule-dir "src" "a.clj") "(ns a) ;; capsule")
          (let [{:keys [task context-source host-pack-built? context-cause context-differences]} (build-task (ctx sha))]
            (is host-pack-built?)
            (is (= [:capsule :files-differ ["src/a.clj"]] [context-source context-cause context-differences]))
            (is (nil? (:task/repo-map task)))))
        (testing "given task B's placeholder at the host's commit and its capsule
                  at task A's → no host pack, and its files read from the capsule's checkout"
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx task-a-sha))]
            (is (= :capsule context-source))
            (is (not host-pack-built?))
            (is (nil? (:task/repo-map task)))
            (is (= ["(ns a) ;; capsule"] (map :content (:task/existing-files task))))))
        (testing "given a placeholder at the capsule's commit with a tracked file the
                  pack does not hold changed on the host → no pack built, since its
                  map would count that file"
          (spit (io/file capsule-dir "src" "a.clj") "(ns a)")
          (spit (io/file path "src" "b.clj") "(ns b) ;; changed on the host")
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx sha))]
            (is (not host-pack-built?))
            (is (= :capsule context-source))
            (is (nil? (:task/repo-map task)))))
        (testing "given a host commit made while the pack is built, of the same tree →
                  the pack is built and not used: the host is no longer at the capsule's commit"
          (spit (io/file path "src" "b.clj") "(ns b)")
          (let [build! impl-context/build-context-pack]
            (with-redefs [impl-context/build-context-pack
                          (fn [& args]
                            (let [pack (apply build! args)]
                              (git! path "commit" "-q" "--allow-empty" "-m" "moved")
                              pack))]
              (let [{:keys [task context-source host-pack-built?]} (build-task (ctx sha))]
                (is host-pack-built?)
                (is (= :capsule context-source))
                (is (nil? (:task/repo-map task)))))))))))

(deftest ^{:stratum 2} test-a-host-checkout-filter-changes-nothing-a-governed-pack-holds
  (with-host-worktree
    (fn [{:keys [path capsule-dir]}]
      ;; The host's own config smudges src/a.clj to upper case on checkout and
      ;; cleans it back, so its file differs from the blob while status reads
      ;; clean. The capsule holds the blob's bytes.
      (doseq [root [path capsule-dir]]
        (spit (io/file root ".gitattributes") "src/a.clj filter=upper\n"))
      (git! path "config" "filter.upper.smudge" "tr a-z A-Z")
      (git! path "config" "filter.upper.clean" "tr A-Z a-z")
      (git! path "add" ".gitattributes")
      (git! path "commit" "-q" "-m" "filter")
      (io/delete-file (io/file path "src" "a.clj"))
      (git! path "checkout" "--" "src/a.clj")
      (let [sha (git! path "rev-parse" "HEAD")]
        (testing "given the smudged host file → status reads it clean"
          (is (= "(NS A)" (slurp (io/file path "src" "a.clj"))))
          (is (= sha (impl-context/host-head path nil))))
        (testing "given a governed run → its pack holds the commit's bytes, not the host's"
          (is (= ["(ns a)" "(NS A)"]
                 (for [opts [{:source :commit} nil]]
                   (->> (impl-context/build-context-pack path ["src/a.clj"] opts)
                        :context-pack :files (filter #(= "src/a.clj" (:path %))) first :content)))))
        (testing "given the capsule at that commit with the blob's bytes → the pack is used"
          (let [{:keys [task context-source host-pack-built?]}
                (build-task (governed-ctx path capsule-dir (capsule sha)))]
            (is host-pack-built?)
            (is (= :worktree context-source))
            (is (some? (:task/repo-map task)))))))))
