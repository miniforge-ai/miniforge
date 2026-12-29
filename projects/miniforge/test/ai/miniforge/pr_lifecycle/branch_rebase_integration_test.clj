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
(ns ai.miniforge.pr-lifecycle.branch-rebase-integration-test
  "A stale pull request's rebase pushes origin's commits of the branch,
   replayed on its base, and no commit that only the worktree holds.
   Project tests: they build repositories and run git against them."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! marker-script! pushed-repo! repo! sha256-format]]
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.branch-rebase :as branch-rebase]
   [ai.miniforge.pr-lifecycle.branch-rebase.replay :as replay]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} base-branch
  "The pull request's base: not main, which a rebase must not assume."
  "develop")

(defn- ^{:stratum 0} add-file!
  "Commit a new file `path` in `worktree` and return the commit."
  [worktree path]
  (fs/create-dirs (fs/parent (fs/path worktree path)))
  (spit (str (fs/path worktree path)) path)
  (git! worktree "add" path)
  (git! worktree "commit" "-q" "-m" path)
  (git! worktree "rev-parse" "HEAD"))

(def ^{:private true :stratum 0} ssh-signer
  "A gpg.ssh.program that needs the key's file, git's sixth argument, and
   writes a stub signature next to its last one, the text to sign."
  (str "#!/bin/sh\ntest -f \"$6\" || exit 1\nfor last; do :; done\n"
       "printf -- '-----BEGIN SSH SIGNATURE-----\\nstub\\n-----END SSH SIGNATURE-----\\n' > \"$last.sig\"\n"))

(def ^{:private true :stratum 0} program-keys
  "A setting for each program that a rebase's git commands could run, as
   git lists it."
  ["core.sshcommand" "core.askpass" "core.gitproxy" "core.alternaterefscommand" "remote.origin.uploadpack"
   "remote.origin.receivepack" "remote.origin.vcs" "remote.--upload-pack=x.promisor" "credential.helper" "credential.https://user:p@ss@example.com.helper"
   "gc.recentobjectshook" "filter..clean" "filter.x.clean" "filter.x.smudge" "filter.x.process" "lfs.extension.x.clean"
   "lfs.extension.x.smudge" "lfs.customTransfer.x.path" "lfs.customTransfer.x.args" "gpg.program" "gpg.openpgp.program"
   "gpg.x509.program" "gpg.ssh.program" "gpg.ssh.defaultkeycommand" "promisor.acceptfromserverurl"])

(defn- ^{:stratum 0} with-global-config
  "The answer of `f` while `settings` are all that git reads outside `repo`,
   and git finds programs in the folder of the repositories too."
  [{:keys [base]} settings f]
  (let [file (str (fs/path base "global-config"))
        env  (shell/parent-env)]
    (doseq [[k v] settings] (git! base "config" "--file" file k v))
    (with-redefs [shell/parent-env (constantly (assoc env "GIT_CONFIG_NOSYSTEM" "1" "GIT_CONFIG_GLOBAL" file "PATH" (str base ":" (get env "PATH"))))]
      (f))))

(defn- ^{:stratum 0} for-checkout
  "Global config that includes `settings` for the repository `worktree` only."
  [{:keys [base worktree]} settings]
  (let [file (str (fs/path base "for-checkout"))]
    (doseq [[k v] settings] (git! base "config" "--file" file k v))
    {(str "includeIf.gitdir:" (fs/canonicalize worktree) "/.path") file}))

(def ^{:private true :stratum 0} needs-helper
  "An address that git reaches with git-remote-fd, which fails at once."
  "fd::none")

(defn- ^{:stratum 0} on-origin
  "The commit `ref` names on origin."
  [{:keys [remote]} ref]
  (git! remote "rev-parse" (str "refs/heads/" ref)))

(defn- ^{:stratum 0} files-on-origin
  "The files of the pull request's branch on origin."
  [{:keys [remote]}]
  (str/split-lines (git! remote "ls-tree" "--name-only" branch)))

(defn- ^{:stratum 0} standing
  "What a refused or failed rebase must leave alone: the branch HEAD is on,
   its commit, whether a rebase is under way, and origin's branch."
  [{:keys [worktree remote]}]
  {:on       (git! worktree "rev-parse" "--symbolic-full-name" "HEAD")
   :head     (git! worktree "rev-parse" "HEAD")
   :rebasing (fs/exists? (fs/path worktree ".git" "rebase-merge"))
   :origin   (git! remote "rev-parse" branch)})

(defn- ^{:stratum 0} around-replay
  "The answer of `f`, with `before!` called just before git replays the
   commits and `after!` just after, each with the directory git runs in."
  [before! after! f]
  (let [git replay/git]
    (with-redefs [replay/git (fn [dir & args]
                               (let [replay? (some #{"rebase"} args)
                                     _       (when replay? (before! dir))
                                     result  (apply git dir args)]
                                 (when replay? (after! dir))
                                 result))]
      (f))))

(defn- ^{:stratum 0} after
  "The answer of `f`, with `change` made of each result of the var `called`."
  [called change f]
  (with-redefs-fn {called (comp change @called)} f))

(defn- ^{:stratum 0} behind
  "An error's code, and the commit it says origin has or may have."
  [{:keys [error]}]
  [(:code error) (get-in error [:data :new-sha])])

(defn- ^{:stratum 0} spy!
  "Write a program at `path` that fails: its path, and a fn: did it run?"
  [path]
  (let [marker (str path ".ran")]
    (marker-script! path marker)
    [(str path) #(fs/exists? marker)]))

(defn- ^{:stratum 0} lose-object!
  "Delete the object `sha`, which is in no pack, from `worktree`'s repository."
  [worktree sha]
  (fs/delete-if-exists (fs/path worktree ".git" "objects" (subs sha 0 2) (subs sha 2))))

(defn- ^{:stratum 0} legacy-remote!
  "Give the remote `named` its `address` where git kept remotes before its
   config had them, and only there."
  [worktree named address]
  (git! worktree "remote" "remove" named)
  (fs/create-dirs (fs/path worktree ".git" "remotes"))
  (spit (str (fs/path worktree ".git" "remotes" named)) (str "URL: " address "\n")))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} once-origin-named-the-base
  "The answer of `f`, with `change!` called once origin named the base's tip."
  [change! f]
  (let [asked (atom [branch base-branch])]
    (after #'fix-head/remote-tip (fn [tip] (when (= base-branch (ffirst (swap-vals! asked rest))) (change!)) tip) f)))

(defn- ^{:stratum 1} rebase!
  "Rebase the pull request of `repo`."
  [{:keys [worktree]}]
  (pr-lifecycle/rebase-pr! worktree branch base-branch))

(defn- ^{:stratum 1} with-stale-repo
  "Call `f` with a `pushed-repo!` whose branch has a commit of its own,
   pushed, and whose base has moved on origin by a commit that writes
   `base-file`. Two older commits are in both. The global config allows a
   push to a repository on this machine, as origin is. The repositories
   are deleted afterwards."
  [base-file f]
  (let [{:keys [base worktree] :as repo} (pushed-repo! "branch-rebase-")]
    (try
      (commit-text! worktree "older\n")
      (git! worktree "checkout" "-q" "-b" base-branch)
      (add-file! worktree base-file)
      (git! worktree "push" "-q" "origin" base-branch)
      (git! worktree "checkout" "-q" branch)
      (git! worktree "branch" "-q" "-D" base-branch)
      (commit-text! worktree "feature\n")
      (git! worktree "push" "-q" "origin" branch)
      (with-global-config repo {"protocol.file.allow" "always"} #(f repo))
      (finally (fs/delete-tree base)))))

(deftest ^{:stratum 1} the-replay-has-the-repositorys-object-format-test
  (testing "given a repository with SHA-256 ids, its origin itself → its commits are replayed"
    (fs/with-temp-dir [dir {}]
      (let [repo (repo! (fs/path dir "repo") {"a.txt" "init\n"} sha256-format)
            _    (git! repo "remote" "add" "origin" (str repo))
            base (add-file! repo "b.txt")
            _    (git! repo "checkout" "-q" "-b" branch "HEAD^")
            tip  (add-file! repo "mine.txt")
            {:keys [ok? data]} (replay/commits! repo base tip)]
        (is ok?)
        (is (= base (git! repo "rev-parse" (str data "^"))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-stale-branch-is-replayed-on-its-base-and-pushed-test
  (with-stale-repo "b.txt"
    (fn [{:keys [worktree] :as repo}]
      (let [{:keys [ok? data]} (rebase! repo)
            {:keys [on head rebasing origin] :as rebased} (standing repo)]
        (testing "given a branch behind its base, checked out at origin's tip → origin has its commit on the base's tip, and so has the local branch"
          (is (= [true {:rebased? true :new-sha head}] [ok? data]))
          (is (= head origin))
          (is (= (on-origin repo base-branch) (git! worktree "rev-parse" "HEAD^")))
          (is (= "feature" (git! worktree "show" "HEAD:a.txt")))
          (is (= "" (git! worktree "status" "--porcelain")))
          (is (= (git! worktree "config" "user.name") (git! worktree "log" "-1" "--format=%cn")))
          (is (= [(str "refs/heads/" branch) false] [on rebasing])))
        (testing "given a branch rebased already → it can be rebased again, and nothing changes"
          (is (dag/ok? (rebase! repo)))
          (is (= rebased (standing repo))))))))

(deftest ^{:stratum 2} commits-only-the-worktree-holds-are-not-pushed-test
  (doseq [[given arrange!] {"a commit on the branch that origin does not have" #(add-file! % "unread.txt")
                            "another branch checked out" #(git! % "checkout" "-q" "-b" "other")
                            "HEAD detached at origin's tip" #(git! % "checkout" "-q" "--detach")
                            "a branch behind origin's" #(git! % "reset" "-q" "--hard" "HEAD^")}]
    (testing (str "given " given " → the rebase is refused, and the worktree and origin stay as they were")
      (with-stale-repo "b.txt"
        (fn [{:keys [worktree] :as repo}]
          (arrange! worktree)
          (let [before (standing repo)]
            (is (= :branch-not-at-origin (get-in (rebase! repo) [:error :code])))
            (is (= before (standing repo)))))))))

(deftest ^{:stratum 2} only-origins-commits-are-replayed-test
  (testing "given an unread commit that a branch named like origin's tip and a replace ref for that tip lead to → it does not reach origin"
    (with-stale-repo "b.txt"
      (fn [{:keys [worktree] :as repo}]
        (let [tip (on-origin repo branch)]
          (git! worktree "checkout" "-q" "--detach")
          (let [unread (add-file! worktree "unread.txt")]
            (git! worktree "checkout" "-q" branch)
            (git! worktree "update-ref" (str "refs/heads/" tip) unread)
            (git! worktree "replace" tip unread)))
        (is (dag/ok? (rebase! repo)))
        (is (= ["a.txt" "b.txt"] (files-on-origin repo)))))))

(deftest ^{:stratum 2} a-worktree-that-cannot-follow-is-reported-test
  (testing "given a lock on the local branch → the error names the commit origin has, and the worktree is as it was"
    (with-stale-repo "b.txt"
      (fn [{:keys [worktree] :as repo}]
        (let [before (standing repo)
              _      (spit (str (fs/path worktree ".git" "refs" "heads" (str branch ".lock"))) "")
              result (rebase! repo)]
          (is (= [:worktree-behind (on-origin repo branch)] (behind result)))
          (is (= (dissoc before :origin) (dissoc (standing repo) :origin)))
          (is (= "" (git! worktree "status" "--porcelain"))))))))

(deftest ^{:stratum 2} a-worktree-switched-meanwhile-is-left-alone-test
  (doseq [[given options] {"another branch checked out" ["-b" "other"] "HEAD detached" ["--detach"]}]
    (testing (str "given " given " during the replay → HEAD and the files stay, and the error names the commit origin has")
      (with-stale-repo "b.txt"
        (fn [{:keys [worktree] :as repo}]
          (let [tip    (on-origin repo branch)
                result (around-replay (constantly nil) (fn [_] (apply git! worktree "checkout" "-q" options)) #(rebase! repo))]
            (is (= [:worktree-behind (on-origin repo branch)] (behind result)))
            (is (= [tip ""] [(git! worktree "rev-parse" "HEAD") (git! worktree "status" "--porcelain")]))))))))

(deftest ^{:stratum 2} an-error-once-origin-has-the-push-names-the-commit-test
  (doseq [[given change code unknown?]
          [["a worktree deleted" #(do (fs/delete-tree %1) %2) :worktree-behind nil]
           ["a push stopped at its deadline" (constantly {:success? false :error "stopped" :timed-out? true}) :push-failed true]]]
    (testing (str "given " given " once origin has the push → the error names the commit, and says when origin's answer is not known")
      (with-stale-repo "b.txt"
        (fn [{:keys [worktree] :as repo}]
          (let [result (after #'release/push-commit! (partial change worktree) #(rebase! repo))]
            (is (= [[code (on-origin repo branch)] unknown?]
                   [(behind result) (get-in result [:error :data :outcome-unknown?])]))))))))

(deftest ^{:stratum 2} what-is-not-committed-is-kept-test
  (testing "given an untracked file where the base adds one → an error before the push, and the file stays"
    (with-stale-repo "b.txt"
      (fn [{:keys [worktree] :as repo}]
        (let [before (standing repo)
              mine (str (fs/path worktree "b.txt"))]
          (spit mine "mine\n")
          (is (= :rebase-failed (get-in (rebase! repo) [:error :code])))
          (is (= [before "mine\n"] [(standing repo) (slurp mine)]))))))
  (testing "given an uncommitted change to a file the base left alone → the branch is rebased, and the change stays"
    (with-stale-repo "b.txt"
      (fn [{:keys [worktree] :as repo}]
        (let [mine (str (fs/path worktree "a.txt"))]
          (spit mine "mine\n")
          (is (dag/ok? (rebase! repo)))
          (is (= ["mine\n" "feature"] [(slurp mine) (git! worktree "show" "HEAD:a.txt")])))))))

(deftest ^{:stratum 2} a-file-with-a-new-date-is-no-change-test
  (testing "given a base that changes a file again, which has a new date in the worktree and the same text → the branch is rebased"
    (with-stale-repo "b.txt"
      (fn [{:keys [worktree] :as repo}]
        (rebase! repo)
        (git! worktree "checkout" "-q" "-b" base-branch (on-origin repo base-branch))
        (spit (str (fs/path worktree "b.txt")) "changed\n")
        (git! worktree "commit" "-q" "-a" "-m" "base moves again")
        (git! worktree "push" "-q" "origin" base-branch)
        (git! worktree "checkout" "-q" branch)
        (fs/set-last-modified-time (fs/path worktree "b.txt") 0)
        (is (dag/ok? (rebase! repo)))
        (is (= "changed\n" (slurp (str (fs/path worktree "b.txt")))))))))

(deftest ^{:stratum 2} a-shallow-checkout-can-be-rebased-test
  (testing "given a clone whose history ends where the branches part → its branch is rebased"
    (with-stale-repo "b.txt"
      (fn [{:keys [base remote] :as repo}]
        (let [shallow (str (fs/path base "shallow"))]
          (git! base "clone" "-q" "--depth" "2" "--no-single-branch" "--branch" branch (str "file://" remote) shallow)
          (doseq [[k v] {"user.email" "t@example.com" "user.name" "t" "commit.gpgsign" "false"}]
            (git! shallow "config" k v))
          (is (fs/exists? (fs/path shallow ".git" "shallow")))
          (is (dag/ok? (rebase! {:worktree shallow})))
          (is (= ["a.txt" "b.txt"] (files-on-origin repo))))))))

(deftest ^{:stratum 2} a-replay-that-conflicts-is-taken-back-test
  (doseq [[given arrange!] {"" (constantly nil)
                            ", and a merge driver in the checkout that would settle it"
                            #(do (git! % "config" "merge.settling.driver" "echo settled > %A")
                                 (spit (str (fs/path % ".git" "info" "attributes")) "* merge=settling\n"))}]
    (testing (str "given a base that changed the same line" given " → an error, the worktree back on the branch with no rebase under way, and origin as it was")
      (with-stale-repo "a.txt"
        (fn [{:keys [worktree] :as repo}]
          (arrange! worktree)
          (let [before (standing repo)]
            (is (= :rebase-failed (get-in (rebase! repo) [:error :code])))
            (is (= before (standing repo)))))))))

(deftest ^{:stratum 2} the-checkout-says-who-commits-and-whether-to-sign-test
  (doseq [[given gpgsign pushed?] [["on, with a key that is not there → nothing is pushed unsigned" "true" false]
                                   ["off, by an empty value → the replay is pushed, by the checkout's committer" "" true]]]
    (testing (str "given signing " given)
      (with-stale-repo "b.txt"
        (fn [{:keys [worktree remote] :as repo}]
          (doseq [[k v] {"gpg.format" "ssh" "user.signingkey" "/no/such/key" "commit.gpgsign" gpgsign "committer.name" "c"}]
            (git! worktree "config" k v))
          (is (= pushed? (dag/ok? (rebase! repo))))
          (is (= (if pushed? "c" "t") (git! remote "log" "-1" "--format=%cn" branch))))))))

(deftest ^{:stratum 2} the-operators-program-signs-with-the-checkouts-key-test
  (doseq [[given signing-key] [["a path from the top of the checkout" "keys/id"]
                               ["a file at its top" "id"]
                               ["a key written out" "key::ssh-ed25519 AAAA/stub"]]]
    (testing (str "given a signing program that the global config names for the checkout alone, a key that the checkout's names by " given
                  ", and a setting there that git's -c would read as another program → the replay is signed with the first two, and the other does not run")
      (with-stale-repo "b.txt"
        (fn [{:keys [base worktree remote] :as repo}]
          (let [signer   (str (fs/path base "sign"))
                [_ ran?] (spy! (fs/path base "program.x=v"))]
            (spit signer ssh-signer)
            (fs/set-posix-file-permissions signer "rwx------")
            (fs/create-dirs (fs/path worktree "keys"))
            (run! #(spit (str (fs/path worktree %)) "stub") ["keys/id" "id"])
            (doseq [[k v] {"user.signingkey" signing-key "commit.gpgsign" "true" (str "gpg.ssh.program=" (fs/path base "program") ".x") "v"}]
              (git! worktree "config" k v))
            (is (dag/ok? (with-global-config repo (for-checkout repo {"gpg.format" "ssh" "gpg.ssh.program" signer}) #(rebase! repo))))
            (is (str/includes? (git! remote "cat-file" "commit" branch) "\ngpgsig -----BEGIN SSH SIGNATURE-----"))
            (is (not (ran?)))))))))

(deftest ^{:stratum 2} an-address-that-picks-a-program-is-refused-test
  (doseq [[since around settings]
          [["the start" (fn [change! f] (change!) (f))
            [["origin's address" {"remote.origin.url" needs-helper}]
             ["origin's address, as a url" {"remote.origin.url" "fd://17"}]
             ["origin's address, the helper's name left out" {"remote.origin.url" "::none"}]
             ["a rewrite of origin's address" {"url.fd::.insteadOf" "/"}]
             ["another remote's address" {"remote.mirror.url" needs-helper}]
             ["origin's address, in a file of its own" {} "origin" needs-helper]
             ["a promisor's address, in a file of its own" {"remote.old.promisor" "true"} "old" needs-helper]
             ["the partial clone's address, in a file of its own" {"extensions.partialClone" "old"} "old" needs-helper]]]
           ["the commits were replayed" #(after #'branch-rebase/replayed (fn [sha] (%1) sha) %2)
            [["a push address" {"remote.origin.pushurl" needs-helper}]
             ["a rewrite of push addresses" {"url.fd::.pushInsteadOf" "/"}]
             ["such a rewrite, and origin in a file of its own" {"url.fd::.pushInsteadOf" "/"} "origin" "/none"]]]]
          [given config remote address] settings]
    (testing (str "given " given " that needs a transport helper since " since " → the rebase is refused, and the message names the helper")
      (with-stale-repo "b.txt"
        (fn [{:keys [worktree] :as repo}]
          (let [before  (standing repo)
                change! #(do (when remote (legacy-remote! worktree remote address))
                             (doseq [[k v] config] (git! worktree "config" k v)))
                {:keys [code message]} (:error (around change! (fn [] (rebase! repo))))]
            (is (= [:rebase-failed true] [code (some? (re-find #"helper git-remote-(fd)?\." message))]))
            (is (= before (standing repo)))))))))

(deftest ^{:stratum 2} test-a-remote-git-finds-no-address-for-is-refused
  (doseq [[given remote settings hidden]
          [["origin with no setting" "origin" [["--remove-section" "remote.origin"]]]
           ["origin with settings but no url" "origin" [["--unset" "remote.origin.url"]]]
           ["origin whose url is its own name" "origin" [["remote.origin.url" "origin"]]]
           ["a partial clone that names a remote with no setting" "lost" [["extensions.partialClone" "lost"]]]
           ["a promisor with no url" "mirror" [["remote.mirror.promisor" "true"]]]
           ["a partial clone that names an address with a user and password" "https://example.invalid/r"
            [["extensions.partialClone" "https://fakeuser:fakepw@example.invalid/r"]] ["fakeuser" "fakepw"]]
           ["a partial clone that names an address with a token as its user" "https://example.invalid/r"
            [["extensions.partialClone" "https://faketoken0123456789@example.invalid/r"]] ["faketoken0123456789"]]
           ["a promisor named by an address with a user and password" "https://example.invalid/r"
            [["remote.https://fakeuser:fakepw@example.invalid/r.promisor" "true"]] ["fakeuser" "fakepw"]]
           (let [token (str "ghp_" (apply str (repeat 36 "a")))]
             ["a partial clone that names an address with a token in its path" "https://example.invalid/[REDACTED]/r"
              [["extensions.partialClone" (str "https://example.invalid/" token "/r")]] [token]])]]
    (testing (str "given " given " → the rebase is refused, naming the remote without its user and password, redacted, "
                  "with a remedy that keeps origin, and origin is as it was")
      (with-stale-repo "b.txt"
        (fn [{:keys [worktree] :as repo}]
          (let [before (standing repo)]
            (doseq [args settings] (apply git! worktree "config" args))
            (let [{:keys [code message]} (:error (rebase! repo))]
              (is (= [:rebase-failed true] [code (str/includes? message (str "the remote " remote " of"))]))
              (is (str/includes? message "Give the remote a url. A remote other than origin can instead be removed"))
              (is (not-any? #(str/includes? (str message) %) hidden) (str message)))
            (is (= before (standing repo)))))))))

(deftest ^{:stratum 2} test-an-address-git-does-not-give-stops-the-rebase
  (testing "given git's answer for origin's address stopped at its bound, or empty → the rebase stops at that answer, and origin is as it was"
    (with-stale-repo "b.txt"
      (fn [repo]
        (let [before (standing repo)
              run    bounded-git/run]
          (doseq [[answer expected] [[{:exit 124 :out "" :err "" :timed-out? true} [:git-failed ""]]
                                     [{:exit 0 :out "" :err ""} [:rebase-failed true]]]
                  :let [asked (atom 0)]]
            (with-redefs [bounded-git/run (fn [dir env args & opts]
                                            (if (some #{"ls-remote"} args)
                                              (do (swap! asked inc) answer)
                                              (apply run dir env args opts)))]
              (let [{:keys [code message]} (:error (rebase! repo))]
                (is (= [expected 1] [[code (if (= :rebase-failed code) (str/includes? message "the remote origin of") message)] @asked])))))
          (is (= before (standing repo))))))))

(deftest ^{:stratum 2} only-the-operator-allows-a-transport-helper-test
  (doseq [[given global for-this local expected]
          [["the global config allows → git runs it" "Always" nil nil [:remote-tip-unavailable true]]
           ["the global config allows as a user's → git runs it" "user" nil nil [:remote-tip-unavailable true]]
           ["the global config allows, but not for this checkout → it does not run" "always" "never" nil [:rebase-failed false]]
           ["the repository's own config allows → it does not run" nil nil "always" [:rebase-failed false]]
           ["the global config allows as a user's, and the repository's own always → it does not run" "user" nil "always" [:rebase-failed false]]]]
    (testing (str "given an origin that needs a transport helper, which " given)
      (with-stale-repo "b.txt"
        (fn [{:keys [base worktree] :as repo}]
          (let [[_ ran?] (spy! (fs/path base "git-remote-probe"))
                allow    (fn [value] (if value {"protocol.probe.allow" value} {}))]
            (git! worktree "config" "remote.origin.url" "probe::origin")
            (doseq [[k v] (allow local)] (git! worktree "config" k v))
            (is (= expected [(get-in (with-global-config repo (merge (allow global) (for-checkout repo (allow for-this))) #(rebase! repo))
                                     [:error :code])
                             (ran?)]))))))))

(deftest ^{:stratum 2} only-the-operator-allows-a-push-to-a-local-origin-test
  (doseq [[given address] [["a path" identity] ["a file:// address" #(str "file://" %)]]
          [says config expected] [["does not allow it → its hook does not run" {} [:rebase-failed false]]
                                  ["allows it → its hook runs" {"protocol.file.allow" "user"} [:push-failed true]]
                                  ["allows it, and gives a group its name → the read of origin's tip is refused, and its hook does not run"
                                   {"protocol.file.allow" "user" "remotes.origin" "origin"} [:remote-tip-unavailable false]]]]
    (testing (str "given an origin that is " given " on this machine, and a global config that " says)
      (with-stale-repo "b.txt"
        (fn [{:keys [base worktree remote] :as repo}]
          (let [[_ ran?] (spy! (fs/path remote "hooks" "pre-receive"))]
            (git! worktree "config" "remote.origin.url" (address remote))
            (git! base "config" "--file" "global-config" "--unset" "protocol.file.allow")
            (is (= expected [(get-in (with-global-config repo config #(rebase! repo)) [:error :code])
                             (ran?)]))))))))

(deftest ^{:stratum 2} a-push-rewrites-origins-address-once-test
  (testing "given a push that would fetch first, from origin's address rewritten twice → the branch is rebased, and no transport helper runs"
    (with-stale-repo "b.txt"
      (fn [{:keys [base worktree remote] :as repo}]
        (let [[_ ran?] (spy! (fs/path base "git-remote-probe"))]
          (doseq [[k v] {"push.negotiate" "true" "remote.origin.url" "once:" (str "url." remote ".insteadOf") "once:" "url.probe::.insteadOf" remote}]
            (git! worktree "config" k (str v)))
          (is (= [true false] [(dag/ok? (rebase! repo)) (ran?)])))))))

(deftest ^{:stratum 2} the-replay-goes-through-no-address-test
  (doseq [[given instead] [["a transport helper" (constantly "fd::")]
                           ["the path of another repository" #(repo! (fs/path % "other") {"o.txt" "o"})]]]
    (testing (str "given a rewrite of the replay's own path into " given " → the branch is rebased")
      (with-stale-repo "b.txt"
        (fn [{:keys [base worktree] :as repo}]
          (let [rewrite! #(git! worktree "config" (str "url." (instead base) ".insteadOf") %)]
            (is (dag/ok? (around-replay rewrite! identity #(rebase! repo))))
            (is (= ["a.txt" "b.txt"] (files-on-origin repo)))))))))

(deftest ^{:stratum 2} a-replay-reaches-the-checkout-as-one-pack-test
  (testing "given commit messages that together are more than the global config lets one pack hold → the branch is rebased, with no file per object"
    (with-stale-repo "b.txt"
      (fn [{:keys [base worktree] :as repo}]
        (doseq [seed [1 2] :let [most-of-a-pack (byte-array 900000)
                                 message        (str (fs/path base "message"))]]
          (.nextBytes (java.util.Random. seed) most-of-a-pack)
          (spit message (.encodeToString (java.util.Base64/getEncoder) most-of-a-pack))
          (git! worktree "commit" "-q" "--allow-empty" "-F" message))
        (git! worktree "push" "-q" "origin" branch)
        (let [loose (git! worktree "count-objects")]
          (is (dag/ok? (with-global-config repo {"pack.packSizeLimit" "1m" "fetch.unpackLimit" "1"} #(rebase! repo))))
          (is (= loose (git! worktree "count-objects"))))))))

(deftest ^{:stratum 2} a-missing-commit-is-not-fetched-test
  (doseq [[given called ref code] [["the branch" #'fix-head/remote-tip branch :branch-not-at-origin]
                                   ["the base" #'branch-rebase/fetch! base-branch :git-failed]]]
    (testing (str "given a checkout that lost the commit of " given ", and a promisor named since the last check → git does not ask the promisor for it")
      (with-stale-repo "b.txt"
        (fn [{:keys [base worktree remote] :as repo}]
          (let [[program ran?] (spy! (fs/path base "program"))
                sha   (on-origin repo ref)
                lose! (fn [answer]
                        (lose-object! worktree sha)
                        (doseq [[k v] {"url" remote "uploadpack" program "promisor" "true"}]
                          (git! worktree "config" (str "remote.mirror." k) v))
                        answer)]
            (is (= [code false] [(get-in (after called lose! #(rebase! repo)) [:error :code]) (ran?)]))))))))

(deftest ^{:stratum 2} a-program-the-repositorys-own-config-names-is-refused-test
  (with-stale-repo "b.txt"
    (fn [{:keys [base worktree] :as repo}]
      (let [[program ran?] (spy! (fs/path base "program"))
            before  (standing repo)
            refused (fn [k] (let [{:keys [code message]} (:error (rebase! repo))]
                              [code (str/includes? (str message) (str/replace k "user:p@ss@" "")) (ran?)]))]
        (doseq [k program-keys, value [program (if (str/starts-with? k "credential.") " " "")]]
          (testing (str "given " k " in the repository's config, as '" value "' → the rebase is refused, the message names it without a password, and the program does not run")
            (git! worktree "config" k value)
            (is (= [:rebase-failed true false] (refused k)))
            (git! worktree "config" "--unset" k)))
        (testing "given a program in the worktree's own config, in the name of a partial clone's remote, or in a file that the repository's includes → refused too"
          (git! worktree "config" "extensions.worktreeConfig" "true")
          (spit (str (fs/path base "included")) (str "[filter \"x\"]\n\tclean = " program "\n"))
          (doseq [[k scope setting value] [["gpg.program" "--worktree" "gpg.program" program]
                                           ["extensions.partialclone" "--local" "extensions.partialClone" (str "--upload-pack=" program)]
                                           ["filter.x.clean" "--local" "include.path" (str (fs/path base "included"))]]]
            (git! worktree "config" scope setting value)
            (is (= [:rebase-failed true false] (refused k)))
            (git! worktree "config" scope "--unset" setting)))
        (is (= before (standing repo)))
        (testing "given an empty credential.helper, which names no program → the branch is rebased"
          (git! worktree "config" "credential.helper" "")
          (is (dag/ok? (rebase! repo))))))))

(deftest ^{:stratum 2} a-submodules-own-config-runs-no-program-test
  (testing "given a base that moves a submodule whose config names a filter, and submodule.recurse → the branch is rebased, and the filter does not run"
    (with-stale-repo "b.txt"
      (fn [{:keys [base worktree] :as repo}]
        (let [[program ran?] (spy! (fs/path base "filter"))
              module (repo! (fs/path base "module") {"m.txt" "one\n"})
              move-base! (fn [change!]
                           (git! worktree "checkout" "-q" "-B" base-branch (on-origin repo base-branch))
                           (change!)
                           (git! worktree "commit" "-q" "-a" "-m" "base")
                           (git! worktree "push" "-q" "origin" base-branch)
                           (git! worktree "checkout" "-q" branch))]
          (move-base! #(git! worktree "-c" "protocol.file.allow=always" "submodule" "--quiet" "add" module "module"))
          (is (dag/ok? (rebase! repo)))
          (git! worktree "submodule" "--quiet" "update" "--init")
          (move-base! #(add-file! (fs/path worktree "module") "n.txt"))
          (git! worktree "submodule" "--quiet" "update")
          (git! (fs/path worktree "module") "config" "filter.x.smudge" program)
          (spit (str (fs/path worktree ".git" "modules" "module" "info" "attributes")) "* filter=x\n")
          (git! worktree "config" "submodule.recurse" "true")
          (is (dag/ok? (rebase! repo)))
          (is (not (ran?))))))))

(deftest ^{:stratum 2} settings-that-cannot-be-read-stop-the-rebase-test
  (testing "given a git that cannot list the checkout's settings, or give the first of two addresses → the rebase stops with that error, asks no more, and origin is as it was"
    (with-stale-repo "b.txt"
      (fn [repo]
        (let [before (standing repo)
              run    bounded-git/run]
          (git! (:worktree repo) "config" "remote.mirror.url" "../mirror")
          (doseq [failing ["config" "ls-remote"] :let [asked (atom [])]]
            (with-redefs [bounded-git/run (fn [dir env args & opts]
                                            (if (some #{failing} args)
                                              {:exit 128 :out "" :err (peek (swap! asked conj failing))}
                                              (apply run dir env args opts)))]
              (is (= [failing [failing]] [(get-in (rebase! repo) [:error :message]) @asked]))))
          (is (= before (standing repo))))))))

(deftest ^{:stratum 2} a-push-that-failed-can-be-tried-again-test
  (testing "given an origin that refuses the push → the local branch has not moved; once origin takes it, the same call succeeds"
    (with-stale-repo "b.txt"
      (fn [{:keys [remote] :as repo}]
        (let [before (standing repo)]
          (git! remote "config" "receive.denyNonFastForwards" "true")
          (is (= [:push-failed false] ((juxt :code (comp :outcome-unknown? :data)) (:error (rebase! repo)))))
          (is (= before (standing repo)))
          (git! remote "config" "receive.denyNonFastForwards" "false")
          (is (dag/ok? (rebase! repo))))))))

(deftest ^{:stratum 2} no-other-branch-moves-test
  (doseq [[given before! during!]
          [["a config that has a rebase move the branches in its range" #(git! % "config" "rebase.updateRefs" "true") identity]
           ["a config that has a fetch of the base move it"
            #(git! % "config" "--add" "remote.origin.fetch" (str "+refs/heads/" base-branch ":refs/heads/stacked")) identity]
           ["the config of a partial clone, without a file of the base, that has a fetch read a bundle first"
            (fn [w]
              (git! w "bundle" "create" "-q" "../bundle" branch)
              (doseq [[k v] {"remote.origin.promisor" "true" "fetch.bundleURI" (str (fs/path (fs/parent w) "bundle"))}] (git! w "config" k v))
              (lose-object! w (git! w "rev-parse" (str "origin/" base-branch ":b.txt")))) identity]
           ["a process that makes the branch a symbolic ref to the other during the replay" identity
            #(git! % "symbolic-ref" (str "refs/heads/" branch) "refs/heads/stacked")]]]
    (testing (str "given another branch at the same commit, and " given " → that branch stays, and no ref is made")
      (with-stale-repo "b.txt"
        (fn [{:keys [worktree] :as repo}]
          (git! worktree "branch" "stacked")
          (before! worktree)
          (let [others #(git! worktree "for-each-ref" "refs/heads/stacked" "refs/bundles")
                before (others)]
            (is (dag/ok? (around-replay (fn [_] (during! worktree)) (constantly nil) #(rebase! repo))))
            (is (= before (others)))))))))

(deftest ^{:stratum 2} a-hook-in-the-config-is-refused-before-it-runs-test
  (doseq [[given event around code pushed?]
          [["before the rebase" "post-index-change" (fn [hook! f] (hook!) (f)) :push-failed false]
           ["before the base is fetched" "reference-transaction" once-origin-named-the-base :push-failed false]
           ["while origin is asked for the tips" "reference-transaction" #(after #'fix-head/remote-tip (fn [tip] (%1) tip) %2) :push-failed false]
           ["during the replay" "post-index-change" #(around-replay (constantly nil) (fn [_] (%1)) %2) :rebase-failed false]
           ["after the push" "reference-transaction" #(after #'release/push-commit! (fn [answer] (%1) answer) %2) :worktree-behind true]
           ["while origin is asked for the branch's tip" nil #(after #'fix-head/remote-tip (fn [tip] (%1) tip) %2) :rebase-failed false]
           ["during the replay" nil #(around-replay (constantly nil) (fn [_] (%1)) %2) :rebase-failed false]
           ["between the replay and the push" nil #(after #'branch-rebase/replayed (fn [sha] (%1) sha) %2) :rebase-failed false]
           ["after the push" nil #(after #'release/push-commit! (fn [answer] (%1) answer) %2) :worktree-behind true]]]
    (testing (str "given a " (if event "hook" "filter") " that the checkout's config defines " given " → the rebase stops, and none of its git commands ran it")
      (with-stale-repo "b.txt"
        (fn [{:keys [base worktree] :as repo}]
          (let [marker (str (fs/path base "hook-ran"))
                before (on-origin repo branch)
                run    (str "touch '" marker "'")
                hook!  #(doseq [[k v] (if event {"hook.marker.command" run "hook.marker.event" event} {"filter.x.clean" run "filter.x.smudge" run})]
                          (git! worktree "config" k v))]
            (spit (str (fs/path worktree ".git" "info" "attributes")) "* filter=x\n")
            (fs/set-last-modified-time (fs/path worktree "a.txt") 0)
            (is (= code (get-in (around hook! #(rebase! repo)) [:error :code])))
            (is (not (fs/exists? marker)))
            (is (= pushed? (not= before (on-origin repo branch))))))))))

(deftest ^{:stratum 2} no-hook-of-the-checkout-runs-test
  (testing "given a script for every hook a fetch, rebase, checkout or push runs → none runs"
    (with-stale-repo "b.txt"
      (fn [{:keys [base worktree] :as repo}]
        (let [marker (str (fs/path base "hook-ran"))]
          (doseq [hook ["pre-rebase" "post-checkout" "post-commit" "post-rewrite" "pre-push" "reference-transaction"]]
            (marker-script! (fs/path worktree ".git" "hooks" hook) marker))
          (is (dag/ok? (rebase! repo)))
          (is (not (fs/exists? marker))))))))

(deftest ^{:stratum 2} a-commit-made-meanwhile-is-not-pushed-test
  (testing "given a process that commits to the branch right after the replay → origin gets the replay alone, the commit stays, and the error names what origin has"
    (with-stale-repo "b.txt"
      (fn [{:keys [worktree] :as repo}]
        (let [unread (promise)
              result (around-replay (constantly nil) (fn [_] (deliver unread (add-file! worktree "unread.txt"))) #(rebase! repo))]
          (is (= [:worktree-behind (on-origin repo branch)] (behind result)))
          (is (= ["a.txt" "b.txt"] (files-on-origin repo)))
          (is (= (deref unread 0 nil) (git! worktree "rev-parse" branch))))))))

(deftest ^{:stratum 2} the-base-is-the-one-origin-names-test
  (testing "given a process that writes a commit into FETCH_HEAD right after the fetch → that commit does not reach origin"
    (with-stale-repo "b.txt"
      (fn [{:keys [worktree] :as repo}]
        (git! worktree "checkout" "-q" "--detach")
        (let [unread (add-file! worktree "unread.txt")
              write! #(do (spit (str (fs/path worktree ".git" "FETCH_HEAD")) (str unread "\t\tunread\n")) %)]
          (git! worktree "checkout" "-q" branch)
          (is (dag/ok? (after #'release/run-bounded write! #(rebase! repo))))
          (is (= ["a.txt" "b.txt"] (files-on-origin repo))))))))

(deftest ^{:stratum 2} an-interrupted-rebase-leaves-nothing-behind-test
  (testing "given an interrupt as the replay starts → an error, the worktree and origin as they were, and the replay's repository gone"
    (with-stale-repo "b.txt"
      (fn [repo]
        (let [before (standing repo)
              ran-in (promise)
              result (around-replay (fn [dir] (deliver ran-in dir) (.interrupt (Thread/currentThread))) (constantly nil) #(rebase! repo))
              interrupted? (Thread/interrupted)]
          (is (= [:rebase-failed true] [(get-in result [:error :code]) interrupted?]))
          (is (= before (standing repo)))
          (is (false? (some-> (deref ran-in 0 nil) fs/exists?))))))))
