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

(def ^{:stratum 0} ^:private linux-link-limit
  "The number of links after which Linux gives up opening a path."
  40)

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

(defn- ^{:stratum 1} link-chain!
  "Make links `path`0 to `path`n, each to the next and the last one to
   `target`, as many as Linux follows. Returns the first."
  [path target]
  (let [links (mapv #(str path %) (range linux-link-limit))]
    (doseq [[link to] (map vector links (concat (map fs/file-name (rest links)) [target]))]
      (fs/create-sym-link link to))
    (first links)))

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
      (fs/create-sym-link (fs/path clone "link") "/dev/null")
      (fs/create-sym-link (str clone "-link") (fs/path clone "link"))
      (doseq [:let [other-case (str/upper-case (str (fs/path clone "notes.txt")))
                    top        (fs/canonicalize clone)
                    chain      (link-chain! (str top "-chain") (str (fs/file-name top) "/notes.txt"))]
              [given config pr pr-head says]
              [["a branch origin does not have" nil pr-7 (assoc (head-at head) :branch "gone") "refs/heads/gone"]
               ["origin's branch is not at the PR's head, but one whose name ends in its name is" nil pr-7 (head-at base) "not at origin's branch"]
               ["a fork's branch, with origin's of that name at the same commit" nil pr-7 (assoc (head-at head) :fork? true) "not at origin's branch"]
               ["a PR of another repository" nil (assoc pr-7 :owner "else") (head-at head) "else/r"]
               ["a PR of the repository that only the push URL names" ["remote.origin.pushurl" "git@github.com:else/r.git"] (assoc pr-7 :owner "else") (head-at head) "else/r"]
               ["a push URL on another host" ["remote.origin.pushurl" "git@gitlab.com:o/r.git"] pr-7 (head-at head) "o/r"]
               ["a hook in the repository's config" ["hook.mine.command" "true"] pr-7 (head-at head) "hook.mine.command"]
               ["config that includes a file of the work tree, which is not there yet" ["include.path" "../shared.gitconfig"] pr-7 (head-at head) "shared.gitconfig"]
               ["config that includes a file elsewhere through a link in the work tree" ["include.path" "../link"] pr-7 (head-at head) "/link"]
               ["config that includes a file elsewhere through a link elsewhere to that one" ["include.path" (str clone "-link")] pr-7 (head-at head) (str clone "/link")]
               ["config that includes a file elsewhere by way of a directory of the work tree" ["include.path" "../sub/../../mine"] pr-7 (head-at head) "/sub/../../mine"]
               ["config that puts the work tree elsewhere" ["core.worktree" (str origin)] pr-7 (head-at head) "work tree at"]
               ["config that includes one for another repository" ["includeIf.gitdir:/else/.path" (str clone "/notes.txt")] pr-7 (head-at head) "notes.txt"]
               ["config that includes one behind as many links as Linux follows, for another repository" ["includeIf.gitdir:/else/.path" chain] pr-7 (head-at head) "notes.txt"]
               ["config that includes a file of the work tree in other letter case" ["include.path" other-case] pr-7 (head-at head) "NOTES.TXT"]]
              ;; Another file when case counts.
              :when (or (not= other-case (second config)) (fs/exists? other-case))]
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

(deftest ^{:stratum 2} test-a-branch-that-git-reads-as-an-option-is-refused
  (with-pr
    (fn [{:keys [origin clone head]}]
      (let [edited (str (fs/path clone ".githooks/reference-transaction"))]
        (spit edited "mine")
        (doseq [branch ["-f" "-"]]
          (git origin "update-ref" (str "refs/heads/" branch) head)
          (testing (str "given a PR whose branch is named " branch " → nil, the reason, and an edit that is not committed stays")
            (refused nil (str "branch " branch " ") #(sut/checkout-pr! clone pr-7 (assoc (head-at head) :branch branch)))
            (is (= "mine" (slurp edited)))
            (is (= "main" (git clone "branch" "--format=%(refname:short)")))))))))

(deftest ^{:stratum 2} test-a-pr-is-checked-out-without-running-a-hook
  (with-pr
    (fn [{:keys [origin clone marker base head]}]
      (testing "given no local branch of the PR's name, one named like its commit, a remote that brings every tag, a record of origin's that points to another branch, and includes that lead back to .git and, for another repository, to a link to itself → it is made there, tracks origin's, no hook or tag comes with it, and the other branch stays"
        (git origin "update-ref" "refs/tags/theirs" head)
        (git clone "config" "remote.origin.tagOpt" "--tags")
        (git clone "update-ref" (str "refs/heads/" head) base)
        (git clone "symbolic-ref" (str "refs/remotes/origin/" head-branch) "refs/heads/main")
        (git clone "config" "include.path" (str ".././../" (fs/file-name clone) "/.git/more"))
        (fs/create-sym-link (str clone "-loop") (str clone "-loop"))
        (git clone "config" "includeIf.gitdir:/else/.path" (str clone "-loop"))
        (is (= {:result head-branch :printed ""} (checkout clone head)))
        (is (= {:branch head-branch :commit head :upstream (str "origin/" head-branch) :notes "head"}
               (state clone)))
        (is (= [head base] (map #(git clone "rev-parse" %) ["@{upstream}" "main"])))
        (is (= "" (git clone "tag")))
        (is (not (fs/exists? marker))))
      (testing "given process defaults that name another worktree, a .git that is a link, a directory inside the clone, and the repository's name in another case → the same checkout"
        (fs/create-dirs (fs/path clone "sub"))
        (fs/move (fs/path clone ".git") (str clone "-git"))
        (fs/create-sym-link (fs/path clone ".git") (str clone "-git"))
        (binding [process/*defaults* (assoc process/*defaults* :extra-env {"GIT_WORK_TREE" "/else"})]
          (is (= head-branch (sut/checkout-pr! (fs/path clone "sub") (assoc pr-7 :owner "O") (head-at head))))))
      (testing "given another work tree of the clone → the same checkout there"
        (let [beside (str clone "-beside")]
          (git clone "checkout" "-q" "main")
          (git clone "worktree" "add" "-q" "--detach" beside)
          (is (= {:result head-branch :printed ""} (checkout beside head)))
          (is (= "main" (git clone "branch" "--show-current"))))))))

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

(deftest ^{:stratum 2} test-a-clone-of-one-branch-gets-the-pr-s
  (with-pr
    (fn [{:keys [clone head]}]
      (testing "given a clone that tracks only main, and maps the PR's branch to one of its own → only the PR's branch is made, and a pull finds origin's"
        (git clone "config" "remote.origin.fetch" "+refs/heads/main:refs/remotes/origin/main")
        (git clone "config" "--add" "remote.origin.fetch" (str "+refs/heads/" head-branch ":refs/heads/mapped"))
        (is (= {:result head-branch :printed ""} (checkout clone head)))
        (is (= [head-branch "main"] (str/split-lines (git clone "branch" "--format=%(refname:short)"))))
        (git clone "config" "--unset" "remote.origin.fetch" "mapped$")
        (git clone "pull" "-q")))))

(deftest ^{:stratum 2} test-work-in-a-local-branch-is-left-alone
  (with-pr
    (fn [{:keys [clone base head]}]
      (doseq [other ["main" "gone"]]
        (testing (str "given a local branch of the PR's name that only points to the branch " other " → nil, a message, and no branch is made or moves")
          (git clone "symbolic-ref" (str "refs/heads/" head-branch) (str "refs/heads/" other))
          (refused nil "points to another" #(sut/checkout-pr! clone pr-7 (head-at head)))
          (git clone "symbolic-ref" "--delete" (str "refs/heads/" head-branch))
          (is (= (str base " main") (git clone "branch" "--format=%(objectname) %(refname:short)")))))
      (git clone "branch" "--no-track" head-branch base)
      (testing "given an edit the PR's files would overwrite, and a branch named like the PR's commit → nil, git's error, and edit and branch are kept"
        (git clone "update-ref" (str "refs/heads/" head) base)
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

(deftest ^{:stratum 2} test-config-that-a-checkout-brings-is-not-used
  (with-pr
    (fn [{:keys [clone base]}]
      (let [file     #(str (fs/path clone %))
            tracking (str "refs/remotes/origin/" head-branch)
            other    (str clone "-other")
            _        (fs/create-dirs (fs/path other ".git"))
            _        (run! #(spit (file %) "") ["filled" "moves"])
            main     (commit! clone "no config")
            _        (spit (file "filled") "[core]\n\tpager = theirs\n")
            _        (spit (file "moves") (str "[core]\n\tworktree = " other "\n"))
            head     (commit! clone "config")]
        (git clone "push" "-q" "origin" (str head ":refs/heads/" head-branch) "-f")
        (git clone "reset" "-q" "--hard" main)
        (git clone "update-ref" tracking base)
        (git clone "config" "extensions.worktreeConfig" "true")
        (doseq [[given target says]
                [["a file for this work tree's config that is a link to one the PR fills" "../filled" "filled"]
                 ["the same, and the PR's file moves the work tree" "../moves" (str "work tree at " (fs/canonicalize other))]]]
          (testing (str "given " given " → nil, the reason, and no git command after that checkout")
            (git clone "checkout" "-q" "main")
            (fs/create-sym-link (file ".git/config.worktree") target)
            (refused nil says #(sut/checkout-pr! clone pr-7 (head-at head)))
            (fs/delete (file ".git/config.worktree"))
            (is (= base (git clone "rev-parse" tracking)))
            (is (= "main" (git clone "for-each-ref" "--format=%(refname:short)" "refs/heads")))))))))

(deftest ^{:stratum 2} test-git-runs-only-the-operator-s-programs
  (with-pr
    (fn [{:keys [clone marker global base head]}]
      (let [theirs    "sh .githooks/post-checkout"
            on-branch (str "includeIf.onbranch:" head-branch ".path")
            branches  #(git clone "for-each-ref" "--format=%(objectname) %(refname:short)" "refs/heads")]
        (spit (str (fs/path clone ".git/info/attributes")) "notes.txt filter=mine\n")
        (spit (str (fs/path clone ".git/on-branch")) (str "[filter \"mine\"]\n\tsmudge = " theirs "\n"))
        (doseq [there? [false true]
                :let   [_      (when there? (git clone "branch" "--no-track" head-branch base))
                        before (branches)]
                [k v says] [["filter.mine.smudge" theirs "filter.mine.smudge"]
                            ["filter.mine.process" theirs "filter.mine.process"]
                            ["core.sshCommand" theirs "core.sshcommand"]
                            ["credential.helper" (str "!" theirs) "credential.helper"]
                            ["remote.other.url" "theirs::o/r" "git-remote-theirs"]
                            [on-branch "on-branch" (str "onbranch:" head-branch)]]]
          (testing (str "given " k " in the repository's own config, and " (if there? "a" "no") " local branch of the PR's name → nil, the reason, no program runs, and no branch is made or moves")
            (git clone "config" k v)
            (refused nil says #(sut/checkout-pr! clone pr-7 (head-at head)))
            (is (not (fs/exists? marker)))
            (is (= [before "main"] [(branches) (git clone "branch" "--show-current")]))
            (git clone "config" "--unset" k)))
        (testing "given a filter in the global config, and a file it includes for the PR's branch alone → the filter runs on the PR's files"
          (git clone "config" "--file" global on-branch (str clone "-on-branch"))
          (git clone "config" "--file" global "filter.mine.smudge" "tr a-z A-Z")
          (git clone "config" "--file" global "filter.mine.clean" "tr A-Z a-z")
          (is (= {:result head-branch :printed ""} (checkout clone head)))
          (is (= ["HEAD" ""] [(slurp (str (fs/path clone "notes.txt"))) (git clone "status" "--porcelain")])))
        (testing "given a program that the repository's own config names since the checkout → false, its name, and nothing is pushed"
          (git clone "config" "core.sshCommand" theirs)
          (refused false "core.sshcommand" #(sut/push! clone pr-7 (head-at head)))
          (is (not (fs/exists? marker))))))))

(deftest ^{:stratum 2} test-a-link-to-the-directory-keeps-its-target
  (with-pr
    (fn [{:keys [clone]}]
      (let [here     (fs/path clone "here")
            other    (str clone "-other")
            link!    #(do (fs/delete-if-exists here) (fs/create-sym-link here %))
            _        (link! ".githooks")
            main     (commit! clone "a link")
            same     (commit! clone "the link as it was")
            _        (link! other)
            moved    (commit! clone "another link")
            propose! #(git clone "push" "-q" "origin" (str % ":refs/heads/" head-branch) "-f")]
        (git clone "reset" "-q" "--hard" main)
        (git clone "worktree" "add" "-q" "--detach" other main)
        (testing "given a path through a link that the PR points at another work tree → nil, the reason, and the other one stays where it is"
          (propose! moved)
          (refused nil (str "leads to " (fs/canonicalize other)) #(sut/checkout-pr! (str here) pr-7 (head-at moved)))
          (is (= [main ""] [(git other "rev-parse" "HEAD") (git other "branch" "--show-current")]))
          (is (= "main" (git clone "for-each-ref" "--format=%(refname:short)" "refs/heads"))))
        (git clone "checkout" "-q" "main")
        (testing "given a path through a link that the PR leaves alone → the PR's branch is checked out"
          (propose! same)
          (is (= {:result head-branch :printed ""} (checkout (str here) same)))
          (is (= same (git clone "rev-parse" "HEAD"))))))))

(deftest ^{:stratum 2} test-an-ignored-file-is-kept
  (doseq [[given local-at] [["no local branch" (constantly nil)] ["one behind the PR" :base] ["one at the PR's head" :head]]]
    (with-pr
      (fn [{:keys [clone head] :as at}]
        (testing (str "given a file that git ignores where the PR has one, and " given " → nil, its name, the file is kept, and no branch is made or moves")
          (git clone "fetch" "-q")
          (some->> (local-at at) (git clone "branch" "--no-track" head-branch))
          (spit (str (fs/path clone ".git/info/exclude")) "pre-push\n")
          (spit (str (fs/path clone ".githooks/pre-push")) "mine")
          (let [branches #(git clone "for-each-ref" "refs/heads")
                before   (branches)]
            (refused nil ".githooks/pre-push" #(sut/checkout-pr! clone pr-7 (head-at head)))
            (is (= before (branches))))
          (is (= "mine" (slurp (str (fs/path clone ".githooks/pre-push"))))))))))

(deftest ^{:stratum 2} test-another-git-command-during-the-checkout-loses-nothing
  (with-pr
    (fn [{:keys [clone base head]}]
      (let [run      command/run-or-report
            local    (str "refs/heads/" head-branch)
            tracking (str "refs/remotes/origin/" head-branch)
            own      (git clone "commit-tree" "-p" base "-m" "own" "HEAD^{tree}")
            beside   (str clone "-beside")
            switch!  #(git clone "checkout" "-q" "main")]
        (doseq [[given word nth-run meanwhile! says at]
                [["switches to main after the PR's commit is checked out" "checkout" 2 switch! nil {local head}]
                 ["leaves the branch at the end" "checkout" 3 #(git clone "checkout" "-q" "--detach") "switched away" {local head}]
                 ["commits to the branch at the end" "checkout" 3 #(commit! clone "mine") "moved feature/hooks" {}]
                 ["commits to the branch while it is not checked out" "checkout" 2 #(git clone "update-ref" local own) "non-fast-forward" {local own}]
                 ["fetches a newer commit of origin's branch" "ls-remote" 1 #(git clone "update-ref" tracking own) nil {tracking own}]
                 ["checks the branch out in another work tree" "checkout" 2 #(git clone "worktree" "add" "-q" beside head-branch) "refusing to fetch" {local base}]]]
          (testing (str "given another git command that " given " → " (or says "no error") ", and no branch loses a commit or moves with files that stay")
            (switch!)
            (git clone "branch" "-f" "--no-track" head-branch base)
            (let [runs (atom 0)]
              (with-redefs [command/run-or-report
                            (fn [dir command]
                              (let [out (run dir command)]
                                (when (and (some #{word} command) (= nth-run (swap! runs inc))) (meanwhile!))
                                out))]
                (refused (when-not says head-branch) (str says) #(sut/checkout-pr! clone pr-7 (head-at head)))))
            (is (= (assoc at "main" base) (into {} (map #(vector % (git clone "rev-parse" %))) (cons "main" (keys at)))))
            (when (fs/exists? beside)
              (is (= "" (git beside "status" "--porcelain"))))))))))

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
        (testing "given an origin or a directory that is gone → false, and the reason"
          (fs/delete-tree origin)
          (refuses clone "r.git")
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
