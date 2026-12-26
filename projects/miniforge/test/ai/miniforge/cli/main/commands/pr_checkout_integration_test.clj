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
(ns ai.miniforge.cli.main.commands.pr-checkout-integration-test
  "Checking out and pushing a PR against real local repositories. Most tests
   take over 100 ms, so they run with the integration tests."
  (:require
   [ai.miniforge.cli.main.commands.pr-checkout :as sut]
   [ai.miniforge.cli.main.commands.pr-checkout.command :as command]
   [ai.miniforge.cli.main.commands.pr-checkout-fixture
    :refer [commit! git head-branch pr-7 with-pr]]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} printed-errors
  "`(run)`'s result and what it printed on stderr."
  [run]
  (let [err (java.io.StringWriter.)
        result (binding [*err* err] (run))]
    {:result result :printed (str err)}))

(defn- ^{:stratum 0} head-at
  "The PR's head at `commit`, as `gh-pr-head` gives it."
  [commit]
  {:branch head-branch :commit commit :fork? false})

(defn- ^{:stratum 0} state
  "Where `clone` is: its branch, commit, upstream and notes.txt."
  [clone]
  {:branch   (git clone "branch" "--show-current")
   :commit   (git clone "rev-parse" "HEAD")
   :upstream (git clone "rev-parse" "--abbrev-ref" "@{upstream}")
   :notes    (slurp (str (fs/path clone "notes.txt")))})

(deftest ^{:stratum 0} test-a-remote-url-names-its-repository
  (doseq [url ["https://github.com/o/r.git" "https://GitHub.com/o/r/" "https://user:token@github.com/o/r"
               "git@github.com:o/r.git" "ssh://git@github.com/o/r" "ssh://git@ssh.github.com:443/o/r.git"]]
    (testing (str "given " url " → o/r")
      (is (= "o/r" (#'sut/github-repository url)))))
  (doseq [url ["https://gitlab.com/o/r.git" "https://github.com:x@example.com/o/r" "https://github.com.example.com/o/r"
               "https://example.com?x@github.com/o/r" "https://example.com#x@github.com/o/r"
               "git@work-account:o/r.git" "github.com/o/r" "https://github.com/x/o/r"]]
    (testing (str "given " url " → nil: not a repository on github.com, or not known to be one")
      (is (nil? (#'sut/github-repository url))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checkout
  "`checkout-pr!` in `clone` of the PR at `commit`, and what it printed."
  [clone commit]
  (printed-errors #(sut/checkout-pr! clone pr-7 (head-at commit))))

(defn- ^{:stratum 1} refused
  "Check that `(run)` answers `answer` and prints `says`."
  [answer says run]
  (let [{:keys [result printed]} (printed-errors run)]
    (is (= answer result))
    (is (str/includes? printed says))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-gh-tells-where-a-pr-s-head-is
  (testing "given gh's answer → the head's branch and commit, and whether it is a fork's"
    (let [asked (atom nil)]
      (with-redefs [process/sh (fn [& call]
                                 (reset! asked call)
                                 {:exit 0 :err "" :out "{\"headRefName\":\"feature/hooks\",\"headRefOid\":\"abc\",\"isCrossRepository\":false}\n"})]
        (is (= {:result (head-at "abc") :printed ""} (printed-errors #(sut/gh-pr-head "." pr-7))))
        (is (= [{:dir "." :env (release/local-git-env) :extra-env release/pinned-object-env}
                "gh" "pr" "view" "7" "--repo" "github.com/o/r" "--json" "headRefName,headRefOid,isCrossRepository"]
               @asked)))))
  (doseq [[given sh says] [["gh fails" (constantly {:exit 1 :out "" :err "no such PR"}) "no such PR"]
                           ["gh is not installed" (fn [& _call] (throw (java.io.IOException. "Cannot run program"))) "Cannot run program"]]]
    (testing (str "given " given " → nil, and the reason")
      (with-redefs [process/sh sh]
        (refused nil says #(sut/gh-pr-head "." pr-7))))))

(deftest ^{:stratum 2} test-a-checkout-that-is-refused-changes-no-branch
  (with-pr
    (fn [{:keys [origin clone marker base head]}]
      (git origin "update-ref" (str "refs/heads/refs/heads/" head-branch) base)
      (doseq [[given config pr pr-head says]
              [["a branch origin does not have" nil pr-7 (assoc (head-at head) :branch "gone") "refs/heads/gone"]
               ["origin's branch is not at the PR's head, but one whose name ends in its name is" nil pr-7 (head-at base) "not at origin's branch"]
               ["a fork's branch, with origin's of that name at the same commit" nil pr-7 (assoc (head-at head) :fork? true) "not at origin's branch"]
               ["a PR of another repository" nil (assoc pr-7 :owner "else") (head-at head) "else/r"]
               ["a PR of the repository that only the push URL names" ["remote.origin.pushurl" "git@github.com:else/r.git"]
                (assoc pr-7 :owner "else") (head-at head) "else/r"]
               ["a push URL on another host" ["remote.origin.pushurl" "git@gitlab.com:o/r.git"] pr-7 (head-at head) "o/r"]
               ["a hook in the repository's config" ["hook.mine.command" "true"] pr-7 (head-at head) "hook.mine.command"]
               ["config that includes a file of the work tree, which is not there yet" ["include.path" "../shared.gitconfig"] pr-7 (head-at head) "shared.gitconfig"]
               ["config that includes one for another branch" ["includeIf.onbranch:x.path" (str clone "/notes.txt")] pr-7 (head-at head) "notes.txt"]]]
        (testing (str "given " given " → nil, and the reason")
          (when config (apply git clone "config" config))
          (refused nil says #(sut/checkout-pr! clone pr pr-head))
          (is (= "main" (git clone "branch" "--format=%(refname:short)")))
          (is (not (fs/exists? marker)))
          (when config (git clone "config" "--unset" (first config)))))
      (testing "given config that is itself a link to a file of the work tree → nil, and its name"
        (fs/move (fs/path clone ".git/config") (fs/path clone "mine.gitconfig"))
        (fs/create-sym-link (fs/path clone ".git/config") "../mine.gitconfig")
        (refused nil "mine.gitconfig" #(sut/checkout-pr! clone pr-7 (head-at head)))))))

(deftest ^{:stratum 2} test-a-pr-is-checked-out-without-running-a-hook
  (with-pr
    (fn [{:keys [origin clone marker base head]}]
      (testing "given no local branch of the PR's name, one named like its commit, and a remote that brings every tag → it is made there, tracks origin's, and no hook or tag comes with it"
        (git origin "update-ref" "refs/tags/theirs" head)
        (git clone "config" "remote.origin.tagOpt" "--tags")
        (git clone "update-ref" (str "refs/heads/" head) base)
        (is (= {:result head-branch :printed ""} (checkout clone head)))
        (is (= {:branch head-branch :commit head :upstream (str "origin/" head-branch) :notes "head"}
               (state clone)))
        (is (= "" (git clone "tag")))
        (is (not (fs/exists? marker))))
      (testing "given process defaults that name another worktree, and the repository's name in another case → the same checkout"
        (binding [process/*defaults* (assoc process/*defaults* :extra-env {"GIT_WORK_TREE" "/else"})]
          (is (= head-branch (sut/checkout-pr! clone (assoc pr-7 :owner "O") (head-at head)))))))))

(deftest ^{:stratum 2} test-a-branch-behind-the-pr-moves-forward
  (doseq [current ["main" head-branch]]
    (with-pr
      (fn [{:keys [clone marker base head]}]
        (git clone "branch" "--no-track" head-branch base)
        (git clone "checkout" "-q" current)
        (git clone "update-ref" (str "refs/heads/" head) base)
        (git clone "config" (str "branch." head-branch ".mergeOptions") "--squash")
        (testing (str "given a local branch behind the PR, with " current " checked out, one named like the PR's commit, and merges that squash → branch and files are the PR's, and no hook runs")
          (is (= {:result head-branch :printed ""} (checkout clone head)))
          (is (= {:branch head-branch :commit head :upstream (str "origin/" head-branch) :notes "head"}
                 (state clone)))
          (is (= "" (git clone "status" "--porcelain")))
          (is (not (fs/exists? marker))))))))

(deftest ^{:stratum 2} test-a-ref-that-points-to-a-branch-is-replaced-not-followed
  (with-pr
    (fn [{:keys [clone base head]}]
      (testing "given a local branch and a record of origin's that both point to another branch → both are at the PR's head, and that branch stays"
        (git clone "update-ref" "refs/heads/aside" base)
        (run! #(git clone "symbolic-ref" (str % head-branch) "refs/heads/aside") ["refs/heads/" "refs/remotes/origin/"])
        (is (= {:result head-branch :printed ""} (checkout clone head)))
        (is (= [head head base] (map #(git clone "rev-parse" %) ["HEAD" "@{upstream}" "refs/heads/aside"])))))))

(deftest ^{:stratum 2} test-a-clone-of-one-branch-gets-the-pr-s
  (with-pr
    (fn [{:keys [clone head]}]
      (testing "given a clone that tracks only main, and maps the PR's branch to one of its own → only the PR's branch is made, and a pull finds origin's"
        (git clone "config" "remote.origin.fetch" "+refs/heads/main:refs/remotes/origin/main")
        (git clone "config" "--add" "remote.origin.fetch" (str "+refs/heads/" head-branch ":refs/heads/mapped"))
        (is (= {:result head-branch :printed ""} (checkout clone head)))
        (is (= [head-branch "main"] (str/split-lines (git clone "branch" "--format=%(refname:short)"))))
        (is (= head (git clone "rev-parse" "HEAD")))
        (git clone "config" "--unset" "remote.origin.fetch" "mapped$")
        (git clone "pull" "-q")))))

(deftest ^{:stratum 2} test-work-in-a-local-branch-is-left-alone
  (with-pr
    (fn [{:keys [clone base head]}]
      (testing "given an edit the PR's files would overwrite, and a branch named like the PR's commit → nil, git's error, and edit and branch are kept"
        (git clone "update-ref" (str "refs/heads/" head) base)
        (git clone "checkout" "-q" "--no-track" "-b" head-branch base)
        (spit (str (fs/path clone "notes.txt")) "my edit")
        (refused nil "notes.txt" #(sut/checkout-pr! clone pr-7 (head-at head)))
        (is (= "my edit" (slurp (str (fs/path clone "notes.txt")))))
        (is (= base (git clone "rev-parse" (str "refs/heads/" head-branch)))))
      (testing "given a local branch with a commit the PR lacks → nil, a message, and the branch still ends at that commit"
        (let [own (commit! clone "own")]
          (git clone "checkout" "-q" "main")
          (refused nil head-branch #(sut/checkout-pr! clone pr-7 (head-at head)))
          (is (= own (git clone "rev-parse" (str "refs/heads/" head-branch))))
          (is (= "main" (git clone "branch" "--show-current"))))))))

(deftest ^{:stratum 2} test-an-ignored-file-is-kept
  (doseq [[given local-at] [["no local branch" (constantly nil)] ["one behind the PR" :base] ["one at the PR's head" :head]]]
    (with-pr
      (fn [{:keys [clone head] :as at}]
        (testing (str "given a file that git ignores where the PR has one, and " given " → nil, its name, and the file is kept")
          (git clone "fetch" "-q")
          (some->> (local-at at) (git clone "branch" "--no-track" head-branch))
          (spit (str (fs/path clone ".git/info/exclude")) "pre-push\n")
          (spit (str (fs/path clone ".githooks/pre-push")) "mine")
          (refused nil ".githooks/pre-push" #(sut/checkout-pr! clone pr-7 (head-at head)))
          (is (= "mine" (slurp (str (fs/path clone ".githooks/pre-push"))))))))))

(deftest ^{:stratum 2} test-a-switch-during-the-checkout-moves-no-other-branch
  (doseq [[nth-checkout says] [[1 nil] [2 nil] [3 "switched away"]]]
    (with-pr
      (fn [{:keys [clone base head]}]
        (testing (str "given another command that switches to main after checkout " nth-checkout " of 3 → " (or says "no error") ", and main stays")
          (git clone "branch" "--no-track" head-branch base)
          (let [run       command/run-or-report
                checkouts (atom 0)]
            (with-redefs [command/run-or-report
                          (fn [dir command]
                            (let [out (run dir command)]
                              (when (and (some #{"checkout"} command) (= nth-checkout (swap! checkouts inc)))
                                (git clone "checkout" "-q" "main"))
                              out))]
              (refused (when-not says head-branch) (str says) #(sut/checkout-pr! clone pr-7 (head-at head)))))
          (is (= base (git clone "rev-parse" "refs/heads/main"))))))))

(deftest ^{:stratum 2} test-a-commit-made-during-the-checkout-stays-in-its-branch
  (with-pr
    (fn [{:keys [clone base head]}]
      (testing "given a local branch that gains a commit while it is compared with the PR's → nil, and it still ends at that commit"
        (let [answer command/exits-zero?
              own    (git clone "commit-tree" "-p" base "-m" "own" "HEAD^{tree}")]
          (git clone "branch" "--no-track" head-branch base)
          (with-redefs [command/exits-zero?
                        (fn [dir command]
                          (when (some #{"merge-base"} command)
                            (git clone "update-ref" (str "refs/heads/" head-branch) own))
                          (answer dir command))]
            (refused nil "but expected" #(sut/checkout-pr! clone pr-7 (head-at head))))
          (is (= own (git clone "rev-parse" (str "refs/heads/" head-branch)))))))))

(deftest ^{:stratum 2} test-a-hook-that-comes-with-the-pr-s-branch-stops-the-move
  (doseq [[given k v says] [["adds a hook on the PR's branch alone" (str "includeIf.onbranch:" head-branch ".path") "on-branch" "hook.mine.command"]]]
    (with-pr
      (fn [{:keys [clone base head]}]
        (testing (str "given config that " given " → nil, its name, and the branch does not move")
          (git clone "branch" "--no-track" head-branch base)
          (spit (str (fs/path clone ".git/on-branch")) "[hook \"mine\"]\n\tcommand = true\n")
          (git clone "config" k v)
          (refused nil says #(sut/checkout-pr! clone pr-7 (head-at head)))
          (is (= base (git clone "rev-parse" (str "refs/heads/" head-branch)))))))))

(deftest ^{:stratum 2} test-a-push-updates-the-pr-s-branch-and-runs-no-hook
  (with-pr
    (fn [{:keys [origin clone marker base head]}]
      (let [refuses (fn [dir says] (refused false says #(sut/push! dir pr-7 (head-at head))))]
        (git clone "checkout" "-q" "main")
        (commit! clone "work on main")
        (checkout clone head)
        (testing "given defaults that name another remote, every branch and tags → only the PR's branch on origin moves, and no hook ran"
          (git clone "remote" "add" "elsewhere" "/tmp/else/r.git")
          (git clone "config" "remote.pushDefault" "elsewhere")
          (git clone "config" "push.default" "matching")
          (git clone "config" "push.followTags" "true")
          (let [fix (commit! clone "fix")]
            (git clone "-c" "tag.gpgsign=false" "tag" "-m" "mine" "mine")
            (is (= {:result true :printed ""} (printed-errors #(sut/push! clone pr-7 (head-at head)))))
            (is (= fix (git origin "rev-parse" (str "refs/heads/" head-branch))))
            (is (= base (git origin "rev-parse" "refs/heads/main")))
            (is (= "" (git origin "tag")))
            (is (not (fs/exists? marker)))))
        (testing "given a hook the repository's config gained since → false, and its name"
          (git clone "config" "hook.mine.command" "true")
          (refuses clone "hook.mine.command")
          (git clone "config" "--unset" "hook.mine.command"))
        (testing "given an origin that is gone → false, and git's error"
          (fs/delete-tree origin)
          (refuses clone "r.git"))
        (testing "given a directory that is gone → false, and the reason"
          (refuses (str clone "-gone") "clone-gone"))))))

(deftest ^{:stratum 2} test-a-push-goes-only-on-top-of-the-head-that-was-checked-out
  (with-pr
    (fn [{:keys [origin clone base head]}]
      (let [on-origin #(git origin "for-each-ref" "--format=%(objectname)" (str "refs/heads/" head-branch))
            refuses   (fn [says] (refused false says #(sut/push! clone pr-7 (head-at head))))]
        (checkout clone head)
        (commit! clone "fix")
        (testing "given origin's branch, rewound since the checkout → false, and it stays there"
          (git origin "update-ref" (str "refs/heads/" head-branch) base)
          (refuses "stale info")
          (is (= base (on-origin))))
        (testing "given origin's branch, deleted since → false, and it is not made again"
          (git origin "update-ref" "-d" (str "refs/heads/" head-branch))
          (refuses "stale info")
          (is (= "" (on-origin))))
        (testing "given an origin that became another repository → false, its name, and nothing moves"
          (git origin "update-ref" (str "refs/heads/" head-branch) head)
          (git clone "config" "remote.origin.pushurl" "git@github.com:else/r.git")
          (refuses "o/r, the PR's repository")
          (git clone "config" "--unset" "remote.origin.pushurl")
          (is (= head (on-origin))))
        (testing "given a local branch that lost the PR's commit → false, a message, and origin's does not move"
          (git clone "reset" "-q" "--hard" base)
          (refuses "no longer has the commit")
          (is (= head (on-origin))))))))

(deftest ^{:stratum 2} test-a-push-goes-to-the-checked-url-and-moves-no-other-branch
  (with-pr
    (fn [{:keys [origin clone base head]}]
      (checkout clone head)
      (doseq [[k v] {"remote.origin.fetch"                (str "+refs/heads/" head-branch ":refs/heads/main")
                     "remote.origin.url"                  "https://github.com/o/r.git"
                     "url.git@github.com:.insteadOf"      "https://github.com/"
                     "url.git@github.com:else/.insteadOf" "git@github.com:o/"
                     "url.git@github.com:else/r.git.pushInsteadOf" "git@github.com:o/r.git"}]
        (git clone "config" k v))
      (let [fix       (commit! clone "fix")
            on-origin #(git origin "rev-parse" (str "refs/heads/" head-branch))
            tracking  (str "refs/remotes/origin/" head-branch)]
        (testing "given a rule for exactly the rewritten URL → false, a message, and nothing moves"
          (git clone "config" "url.git@github.com:else/r.git.insteadOf" "git@github.com:o/r.git")
          (refused false "A URL rule in git's config" #(sut/push! clone pr-7 (head-at head)))
          (is (= head (on-origin)))
          (git clone "config" "--unset" "url.git@github.com:else/r.git.insteadOf"))
        (testing "given config that maps the PR's branch to a local one and rewrites the rewritten URL, for a push too, a tracking ref that points to a branch, and a branch named like the commit → origin's branch and the record of it move, and no other"
          (git clone "update-ref" "refs/heads/aside" head)
          (git clone "symbolic-ref" tracking "refs/heads/aside")
          (git clone "update-ref" (str "refs/heads/" fix) head)
          (is (= {:result true :printed ""} (printed-errors #(sut/push! clone pr-7 (head-at head)))))
          (is (= [fix fix base head]
                 (cons (on-origin) (map #(git clone "rev-parse" %) [tracking "refs/heads/main" "refs/heads/aside"])))))
        (testing "given a tracking ref that a fetch moved since → the push counts, and it stays there"
          (git clone "update-ref" tracking base)
          (is (= {:result true :printed ""} (printed-errors #(sut/push! clone pr-7 (head-at fix)))))
          (is (= base (git clone "rev-parse" tracking))))))))

(deftest ^{:stratum 2} test-only-the-exact-branch-and-commit-count
  (with-pr
    (fn [{:keys [origin clone base head]}]
      (let [refuses (fn [says] (refused false says #(sut/push! clone pr-7 (head-at head))))]
        (git clone "fetch" "-q")
        (testing "given a replace ref for the PR's commit → the files are the PR's"
          (git clone "replace" head base)
          (is (= head-branch (:result (checkout clone head))))
          (is (= "head" (slurp (str (fs/path clone "notes.txt")))))
          (git clone "replace" "-d" head))
        (testing "given a local branch without the PR's commit, and a replace ref that says it has it → false, and origin's branch stays"
          (git clone "reset" "-q" "--hard" base)
          (git clone "replace" "--graft" (commit! clone "beside") head)
          (refuses "no longer has the commit"))
        (testing "given no local branch, and a tag that git finds by its name → false, and origin's branch stays"
          (git clone "checkout" "-q" "main")
          (git clone "branch" "-D" head-branch)
          (git clone "update-ref" (str "refs/tags/refs/heads/" head-branch) head)
          (refuses (str "refs/heads/" head-branch)))
        (is (= head (git origin "rev-parse" (str "refs/heads/" head-branch))))))))

(deftest ^{:stratum 2} test-a-submodule-is-left-alone
  (with-pr
    (fn [{:keys [origin clone base]}]
      (testing "given submodule.recurse, and a PR that moves a submodule → the checkout, of a new branch and of one behind the PR, and the push do not touch it"
        (let [library (str (fs/path (fs/parent (fs/parent origin)) "library"))
              module  (str (fs/path clone "module"))
              _       (git clone "init" "-q" "-b" "main" library)
              old     (commit! library "old")
              _       (git clone "clone" "-q" library module)
              new     (commit! library "new")
              gitlink #(git clone "update-index" "--add" "--cacheinfo" (str "160000," % ",module"))]
          (spit (str (fs/path clone ".gitmodules")) (str "[submodule \"module\"]\n\tpath = module\n\turl = " library "\n"))
          (git clone "config" "submodule.module.url" library)
          (commit! clone "with a submodule")
          (gitlink new)
          (let [head (git clone "commit-tree" "-p" "HEAD" "-m" "newer submodule" (git clone "write-tree"))]
            (gitlink old)
            (git clone "push" "-q" "-f" "origin" (str head ":refs/heads/" head-branch))
            (git clone "config" "submodule.recurse" "true")
            (doseq [local-branch [nil base]]
              (when local-branch
                (git clone "-c" "submodule.recurse=false" "checkout" "-q" "main")
                (git clone "branch" "-f" head-branch local-branch))
              (is (= {:result head-branch :printed ""} (checkout clone head)))
              (is (= head (git clone "rev-parse" "HEAD")))
              (is (= old (git module "rev-parse" "HEAD")))
              (is (not (str/includes? (git module "cat-file" "--batch-all-objects" "--batch-check") new)))))
          ;; Git skips a submodule that lacks one of the commits it looks for.
          (git module "fetch" "-q")
          (commit! module "mine")
          (commit! clone "my submodule")
          (is (= {:result true :printed ""} (printed-errors #(sut/push! clone pr-7 (head-at (git clone "rev-parse" "HEAD~"))))))
          (is (= new (git library "rev-parse" "main"))))))))
