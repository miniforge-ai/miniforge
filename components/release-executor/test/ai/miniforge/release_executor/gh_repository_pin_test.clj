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
(ns ai.miniforge.release-executor.gh-repository-pin-test
  "A host-mode release runs every gh PR command against origin's
   repository, `<host>/<owner>/<repo>` as -R, GH_REPO and GH_HOST,
   whatever other remotes the worktree has (`push-auth/url-repository`,
   `core/step-scope-github-token`, git.clj's gh calls)."
  (:require
   [ai.miniforge.release-executor.core :as core]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private origin
  "The worktree's origin."
  "https://github.com/me/r.git")

(def ^{:stratum 0} ^:private origin-repository
  "origin's repository, as gh is given it."
  "github.com/me/r")

(def ^{:stratum 0} ^:private prepared
  "A prepared release of feat/x onto main."
  {:branch "feat/x" :base-branch "main" :commit-sha (apply str (repeat 40 "a"))
   :release-meta {:release/pr-title "t" :release/pr-body ""}})

(defn- ^{:stratum 0} listing
  "`git remote -v` output for REMOTES, each [name url], fetching and pushing alike."
  [remotes]
  (apply str (for [[remote url] remotes]
               (str remote "\t" url " (fetch)\n" remote "\t" url " (push)\n"))))

(defn- ^{:stratum 0} gh-call
  "The [argv opts] of the first call among CALLS that is `gh pr COMMAND`."
  [calls command]
  (first (filter #(= ["gh" "pr" command] (subvec (first %) 0 3)) calls)))

(defn- ^{:stratum 0} flag-value
  "The word after FLAG in ARGV."
  [argv flag]
  (second (drop-while #(not= flag %) argv)))

(def ^{:stratum 0} ^:private on-feat-x
  "The git lookups of a PR's head (`pr-lookup/branch-argv`,
   `pr-lookup/push-url-argv`) in a worktree on feat/x, by argv, for a
   push URL."
  (fn [push-url]
    {["git" "branch" "--show-current"]                   "feat/x\n"
     ["git" "remote" "get-url" "--push" "--all" "origin"] (str push-url "\n")}))

(defn- ^{:stratum 0} gh-reply
  "gh's reply to ARGV: a PR URL for `create`, else nothing, as `list`
   prints when the branch has no PR."
  [argv]
  {:exit 0 :out (if (= "create" (nth argv 2)) "https://github.com/me/r/pull/7\n" "") :err ""})

(deftest ^{:stratum 0} test-origin-s-url-names-the-repository-gh-runs-against
  (testing "given an https, scp-like or ssh URL of <owner>/<repo>, with or without .git → <host>/<owner>/<repo>,
            ssh.github.com read as github.com"
    (doseq [[url repository] [["https://github.com/me/r.git" "github.com/me/r"] ["git@github.com:me/r.git" "github.com/me/r"]
                              ["github.com:me/r" "github.com/me/r"] ["ssh://git@ssh.github.com:443/me/r.git" "github.com/me/r"]
                              ["https://tenant.ghe.com/me/r/" "tenant.ghe.com/me/r"]]]
      (is (= repository (push-auth/url-repository url)) url)))
  (testing "given a local path, an SSH address off github.com, a path that is not <owner>/<repo>, a query, or a
            remote-helper address → nil"
    (doseq [url ["/srv/r.git" "file:///srv/r.git" "git@ghes.example.com:me/r.git" "https://github.com/me/r/pulls"
                 "https://github.com/me/.." "https://github.com/-me/r" "https://github.com/me/r.git?x=1"
                 "github.com::https://github.com/me/r.git"]]
      (is (nil? (push-auth/url-repository url)) url))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} create-existing
  "git/create-pr! against origin's repository, with PR-OPTS merged in, from
   a worktree on feat/x pushing to PUSH-URL, where gh reports the PR exists
   and its lookup prints LOOKED-UP. Returns the result and each [argv opts]
   gh ran with."
  [push-url pr-opts looked-up]
  (let [calls (atom [])
        git   (on-feat-x push-url)]
    (with-redefs [shell/run-bounded (fn [argv opts]
                                      (cond
                                        (= "git" (first argv)) {:exit 0 :out (get git argv "") :err ""}
                                        (= "create" (nth argv 2)) (do (swap! calls conj [argv opts])
                                                                      {:exit 1 :out "" :err "a pull request for branch already exists"})
                                        :else (do (swap! calls conj [argv opts]) {:exit 0 :out looked-up :err ""})))]
      [(git/create-pr! "/tmp/wt" (merge {:title "t" :body "b" :base-branch "main" :repository origin-repository} pr-opts)
                       "tok-4242")
       @calls])))

(def ^{:stratum 1} ^:private pinned-env
  "The env every gh command against origin's repository carries."
  {"GH_REPO" origin-repository "GH_HOST" "github.com"})

(defn- ^{:stratum 1} host-publish
  "Publish `prepared`, with PREPARED-KEYS merged in, on the host from a
   worktree on feat/x whose origin is ORIGIN-URL and whose `git remote -v`
   lists REMOTES, with CONTEXT merged into the release context. The
   prepared check, the push and the PR doc pass; gh lists no PR, opens #7
   and edits its blank body. Returns the result and each [argv opts] gh
   ran with."
  [origin-url remotes & {:keys [prepared-keys context]}]
  (let [calls (atom [])
        git   (assoc (on-feat-x origin-url) ["git" "remote" "-v"] (listing remotes))]
    (with-redefs [git/bounded-exec!          (fn [_ argv _] {:success? true :output (get git argv origin-url)})
                  core/step-verify-prepared  identity
                  core/step-push             identity
                  core/step-generate-pr-doc  identity
                  shell/run-bounded          (fn [argv opts] (swap! calls conj [argv opts]) (gh-reply argv))]
      [(pipeline/publish-release (merge prepared prepared-keys)
                                 (merge {:worktree-path "/tmp/wt" :create-pr? true :github-token "tok-4242"}
                                        context))
       @calls])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-worktree-with-an-upstream-or-github-remote-gets-its-pr-in-origin
  (testing "given origin and an upstream or github remote on another repository → gh lists, opens and edits the
            PR in origin's repository, with -R, GH_REPO and GH_HOST, and the base as given"
    (doseq [other ["upstream" "github"]]
      (let [[result calls] (host-publish origin [["origin" origin] [other "https://github.com/up/r.git"]])]
        (is (:success? result) other)
        (doseq [command ["list" "create" "edit"]
                :let [[argv opts] (gh-call calls command)]]
          (is (= origin-repository (flag-value argv "-R")) (str other " " command))
          (is (= pinned-env (select-keys (:extra-env opts) ["GH_REPO" "GH_HOST"])) (str other " " command)))
        (is (= "main" (flag-value (first (gh-call calls "create")) "--base")) other)))))

(deftest ^{:stratum 2} test-a-stacked-release-gets-its-pr-in-origin-on-its-parent
  (testing "given a release stacked on feat/parent in a worktree with an upstream remote → gh opens the PR in
            origin's repository with --base feat/parent"
    (let [[result calls] (host-publish origin [["origin" origin] ["upstream" "https://github.com/up/r.git"]]
                                       :prepared-keys {:base-branch "feat/parent"})
          [argv opts]    (gh-call calls "create")]
      (is (:success? result))
      (is (= origin-repository (flag-value argv "-R")))
      (is (= "feat/parent" (flag-value argv "--base")))
      (is (= pinned-env (select-keys (:extra-env opts) ["GH_REPO" "GH_HOST"]))))))

(deftest ^{:stratum 2} test-an-origin-that-names-no-repository-fails-before-gh-runs
  (testing "given an origin at a local path or an SSH address off github.com → the release fails naming the
            repository, and gh never runs"
    (doseq [url ["/srv/r.git" "git@ghes.example.com:me/r.git"]]
      (let [[result calls] (host-publish url [["origin" url]])]
        (is (= :pr-repository-unknown (get-in result [:errors 0 :type])) url)
        (is (empty? calls) url)))))

(deftest ^{:stratum 2} test-a-target-repository-that-is-not-origin-s-fails-before-gh-runs
  (testing "given a :target-repository other than origin's → the release fails naming both, and gh never runs"
    (let [[result calls] (host-publish origin [["origin" origin]] :context {:target-repository "github.com/up/r"})]
      (is (= :pr-repository-differs (get-in result [:errors 0 :type])))
      (is (re-find #"github.com/up/r.*github.com/me/r" (get-in result [:errors 0 :message])))
      (is (empty? calls))))
  (testing "given origin's repository as the target, in another case → the PR opens in origin's"
    (let [[result calls] (host-publish origin [["origin" origin]] :context {:target-repository "GitHub.com/ME/r"})]
      (is (:success? result))
      (is (= origin-repository (flag-value (first (gh-call calls "create")) "-R"))))))

(deftest ^{:stratum 2} test-a-pr-that-already-exists-is-read-back-from-origin-s-repository
  (testing "given gh reporting the PR exists → gh pr view in origin's repository names the PR by its branch when
            its head is in origin's owner, and as <owner>:<branch> from another owner"
    (doseq [[push-url selector] [[origin "feat/x"] ["https://github.com/fork/r.git" "fork:feat/x"]]]
      (let [[r calls]   (create-existing push-url {} "https://github.com/me/r/pull/7\n")
            [argv opts] (gh-call calls "view")]
        (is (= 7 (:pr-number r)) push-url)
        (is (= ["gh" "pr" "view" "-R" origin-repository selector] (subvec argv 0 6)) push-url)
        (is (= pinned-env (select-keys (:extra-env opts) ["GH_REPO" "GH_HOST"])) push-url))))
  (testing "given a head branch named to create-pr! → gh lists the open PRs from it in origin's repository"
    (let [[r calls]   (create-existing origin {:head-branch "feat/x"} "https://github.com/me/r/pull/7\tme\tr\tfalse\n")
          [argv opts] (gh-call calls "list")]
      (is (= 7 (:pr-number r)))
      (is (= ["gh" "pr" "list" "-R" origin-repository "--head" "feat/x"] (subvec argv 0 7)))
      (is (= pinned-env (select-keys (:extra-env opts) ["GH_REPO" "GH_HOST"]))))))
