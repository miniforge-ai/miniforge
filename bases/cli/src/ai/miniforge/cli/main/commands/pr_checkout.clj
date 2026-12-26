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
(ns ai.miniforge.cli.main.commands.pr-checkout
  "Checks out a PR in the operator's checkout, and pushes from it, with git
   hooks off. A PR can add a hook file, and with a relative
   `core.hooksPath` git would run it during `gh pr checkout` or a plain
   `git push`. gh is used only to look things up.

   `pr` is what `pr-lifecycle/parse-pr-url` makes of the PR's URL: its
   `:owner`, `:repo` and `:number`. `head` is what `gh-pr-head` returns."
  (:require
   [ai.miniforge.cli.main.commands.pr-checkout.command :as command]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private remote
  "The remote a PR is fetched from and pushed to."
  "origin")

(defn- ^{:stratum 0} repository
  "The GitHub repository of `pr`, as `owner/repo`."
  [{:keys [owner repo]}]
  (str owner "/" repo))

(defn- ^{:stratum 0} github-repository
  "The `owner/repo` that the remote URL `url` names on github.com, or nil
   when its host is another or an SSH alias."
  [url]
  (second (re-matches #"(?i)(?:(?:https|ssh)://(?:[^@/?#]+@)?(?:ssh\.)?github\.com(?::\d+)?/|(?:[^@/:]+@)?github\.com:/?)([^/]+/[^/]+?)(?:\.git)?/?" url)))

(defn- ^{:stratum 0} branch-ref
  "The full name of `branch`, on origin and in a checkout."
  [branch]
  (str "refs/heads/" branch))

(defn- ^{:stratum 0} no-configured-hook?
  "Whether the repository's own config at `dir` defines no hook: git runs
   one even with `core.hooksPath` off. Prints what it found."
  [dir]
  (if-let [{:keys [error]} (release/config-hooks-failure (str dir) pr-lifecycle/hooks-disabled-git-args)]
    (display/print-error (messages/t :pr/checkout-config-hooks {:error error}))
    true))

(defn- ^{:stratum 0} commit-at
  "The commit that `ref` names in `dir`, or nil after printing git's error."
  [dir ref]
  (some-> (command/run-or-report dir (command/git "rev-parse" ref)) str/trim))

(defn- ^{:stratum 0} on-branch?
  "Whether `branch` is the one checked out in `dir`. Prints an error when
   not, as when another git command switched it."
  [dir branch]
  (or (= branch (some-> (command/run-or-report dir (command/git "branch" "--show-current")) str/trim))
      (display/print-error (messages/t :pr/checkout-switched {:branch branch}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} gh-pr-head
  "What gh says about the head of `pr`: its `:branch`, its `:commit`, and
   `:fork?`, whether the branch is in another repository. Nil when gh
   fails, after printing its error. The repository is given in full, so
   GH_REPO, GH_HOST and the remotes at `dir` do not choose another."
  [dir {:keys [number] :as pr}]
  (when-let [out (command/run-or-report dir ["gh" "pr" "view" (str number)
                                             "--repo" (str "github.com/" (repository pr))
                                             "--json" "headRefName,headRefOid,isCrossRepository"])]
    (let [{:keys [headRefName headRefOid isCrossRepository]} (json/parse-string out true)]
      {:branch headRefName :commit headRefOid :fork? isCrossRepository})))

(defn ^{:stratum 1} in-repository-of
  "Call `f`, and have each gh command it runs ask about the repository of
   `pr`. gh otherwise goes by GH_REPO, GH_HOST and the remotes, and the
   repository those name can have a PR of the same number. The commands also
   start without the variables that bind git to another repository."
  [pr f]
  (binding [process/*defaults* (-> process/*defaults*
                                   (assoc :env (release/local-git-env))
                                   (update :extra-env #(assoc (release/without-repository-env %)
                                                              "GH_HOST" "github.com" "GH_REPO" (repository pr))))]
    (f)))

(defn- ^{:stratum 1} remote-of-pr?
  "Whether each URL that `dir` fetches from and pushes to as `remote` names
   the repository of `pr`, whatever the case of its letters. Prints an error
   when not."
  [dir pr]
  (let [urls  #(some-> (command/run-or-report dir (apply command/git "remote" "get-url" "--all" %&))
                       str/split-lines)
        named (map github-repository (concat (urls remote) (urls "--push" remote)))]
    (if (and (seq named) (every? #(.equalsIgnoreCase (repository pr) (str %)) named))
      true
      (display/print-error
       (messages/t :pr/checkout-other-remote {:remote remote :repository (repository pr)})))))

(defn- ^{:stratum 1} push-moves-no-branch?
  "Whether a push of `branch` from `dir` moves no local branch. After a push
   git also moves the ref that the remote's config maps the branch to. Prints
   an error when that is a local branch."
  [dir branch]
  (when-let [mapped (command/run-or-report
                     ;; The upstream is that ref once the branch's remote is
                     ;; the one pushed to, which config elsewhere can change.
                     dir (command/git "-c" (str "branch." branch ".remote=" remote)
                                      "for-each-ref" "--format=%(upstream)" (branch-ref branch)))]
    (or (not (str/starts-with? mapped (branch-ref "")))
        (display/print-error
         (messages/t :pr/push-moves-branch {:remote remote :branch branch :mapped (str/trim mapped)})))))

(defn- ^{:stratum 1} move-branch!
  "Check out the local branch of `head` in `dir` and move it forward to the
   PR's commit. Returns whether it is there, after printing why when it is
   not. When git cannot move it, for an edit in the way, the branch can be
   checked out where it was."
  [dir {:keys [number]} {:keys [branch commit]}]
  (let [run #(command/run-or-report dir (apply command/git %&))
        ok? #(or % (display/print-error
                    (messages/t :pr/checkout-diverged {:branch branch :n number})))]
    (and (ok? (command/exits-zero? dir (command/git "merge-base" "--is-ancestor" (branch-ref branch) commit)))
         (run "checkout" "--no-recurse-submodules" "--no-overwrite-ignore" branch "--")
         ;; Config can apply to one branch only.
         (no-configured-hook? dir)
         (on-branch? dir branch)
         ;; Unlike `checkout -B`, this never drops a commit the branch gained
         ;; since the check above. It exits 0 when that is on top of the PR's.
         (run "merge" "--ff-only" "--no-autostash" "--no-overwrite-ignore" commit)
         (ok? (= commit (commit-at dir (branch-ref branch)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} push!
  "Push `dir`'s local branch, which `checkout-pr!` checked out at `head`, to
   the branch of that name in the repository of `pr`, and nothing else,
   whatever git's config says. Returns whether git pushed, after printing
   why when it did not.

   It refuses when the local branch lost the commit of `head`, and when
   origin's branch is no longer at that commit, moved or deleted."
  [dir pr {:keys [branch commit]}]
  (let [ref (branch-ref branch)
        tip (when (and (no-configured-hook? dir)
                       (remote-of-pr? dir pr)
                       (push-moves-no-branch? dir branch))
              (commit-at dir ref))]
    (boolean (and tip
                  ;; The lease turns off git's own check of this.
                  (or (command/exits-zero? dir (command/git "merge-base" "--is-ancestor" commit tip))
                      (display/print-error (messages/t :pr/push-without-head {:branch branch})))
                  (command/run-or-report dir (command/git "push" "--no-recurse-submodules" "--no-follow-tags"
                                                          (str "--force-with-lease=" ref ":" commit)
                                                          remote (str tip ":" ref)))))))

(defn ^{:stratum 2} checkout-pr!
  "Check out `pr` in `dir` at the commit of `head`, on a local branch named
   for its branch, with that branch on origin as its upstream. Returns the
   branch name, or nil when it could not, after printing why.

   It refuses a fork's PR, and one when origin is not its repository or
   origin's branch is not at that commit: a push would then miss the PR.

   A local branch of that name moves forward to the commit, files included.
   One with a commit the PR lacks is left as it is, and so is a file in the
   way, ignored or not."
  [dir {:keys [number] :as pr} {:keys [branch commit fork?] :as head}]
  (let [local    (branch-ref branch)
        tracking (str "refs/remotes/" remote "/" branch)
        run      #(command/run-or-report dir (apply command/git %&))]
    (when (and (no-configured-hook? dir)
               (remote-of-pr? dir pr)
               ;; The empty refmap keeps the mappings in the remote's config
               ;; from moving other branches.
               (run "fetch" "--refmap=" "--no-tags" "--no-recurse-submodules" remote (str "+" local ":" tracking))
               (or (and (false? fork?)
                        (= commit (commit-at dir tracking)))
                   (display/print-error
                    (messages/t :pr/checkout-head-elsewhere {:remote remote :branch branch :n number})))
               (if (command/exits-zero? dir (command/git "show-ref" "--verify" "--quiet" local))
                 (move-branch! dir pr head)
                 (run "checkout" "--no-recurse-submodules" "--no-overwrite-ignore" "--no-track" "-b" branch commit))
               (on-branch? dir branch)
               ;; Not `branch --set-upstream-to`: it refuses a clone that
               ;; tracks only its main branch.
               (run "config" (str "branch." branch ".remote") remote)
               (run "config" (str "branch." branch ".merge") local))
      branch)))
