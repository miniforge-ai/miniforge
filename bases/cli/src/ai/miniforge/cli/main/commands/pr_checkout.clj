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
  "The commit that `ref`, a full name, has in `dir`, or nil after printing
   git's error. Unlike `rev-parse`, this finds no tag in its place."
  [dir ref]
  (some-> (command/run-or-report dir (command/git "show-ref" "--verify" "--hash" ref)) str/trim))

(defn- ^{:stratum 0} on-branch?
  "Whether `dir` has `branch` checked out. Prints an error when not."
  [dir branch]
  (or (= branch (some-> (command/run-or-report dir (command/git "branch" "--show-current")) str/trim))
      (display/print-error (messages/t :pr/checkout-switched {:branch branch}))))

(defn- ^{:stratum 0} commit-named
  "What git takes for the commit `id` alone: a bare id can name a branch."
  [id]
  (str id "^{commit}"))

(defn- ^{:stratum 0} check-out!
  "Run git's checkout with `args` in `dir`. It leaves submodules and ignored
   files alone. Returns nil, after printing git's error, when it fails."
  [dir & args]
  (command/run-or-report dir (apply command/git "checkout" "--no-recurse-submodules" "--no-overwrite-ignore" args)))

(defn- ^{:stratum 0} push-to-url!
  "Push `refspec` from `dir` to `url` and nowhere else, if origin's `ref` is
   still at `commit`. Returns nil, after printing why, when git did not."
  [dir url refspec {:keys [ref commit]}]
  (let [;; A remote for this command alone. After a push to origin, git also
        ;; moves any ref that its config maps the branch to.
        once    (str "miniforge-" (random-uuid))
        ;; Git has applied its rewrite rules to this URL already. The last
        ;; option, as the longest match, leaves it as it is.
        options (mapcat #(vector "-c" (str % url))
                        [(str "remote." once ".url=") (str "remote." once ".pushurl=") (str "url." url ".insteadOf=")])
        run     #(command/run-or-report dir (apply command/git (concat options %&)))]
    (if (= url (some-> (run "ls-remote" "--get-url" once) str/trim))
      (run "push" "--no-recurse-submodules" "--no-follow-tags" (str "--force-with-lease=" ref ":" commit) once refspec)
      (display/print-error (messages/t :pr/push-redirected)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} tracking-ref
  "The full name of the ref that says where `branch` is on origin."
  [branch]
  (str "refs/remotes/" remote "/" branch))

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

(defn- ^{:stratum 1} push-url
  "The URL that `dir` pushes to as `remote`. Nil, after printing an error,
   unless each URL it fetches from and pushes to names the repository of
   `pr`, whatever the case of its letters."
  [dir pr]
  (let [urls   #(some-> (command/run-or-report dir (apply command/git "remote" "get-url" "--all" %&))
                        str/split-lines)
        pushed (urls "--push" remote)]
    (if (and (seq pushed)
             (every? #(.equalsIgnoreCase (repository pr) (str (github-repository %)))
                     (concat pushed (urls remote))))
      (first pushed)
      (display/print-error
       (messages/t :pr/checkout-other-remote {:remote remote :repository (repository pr)})))))

(defn- ^{:stratum 1} move-branch!
  "Check out the local branch of `head` in `dir` and move it forward to the
   PR's commit. Returns nil, after printing why, when git did not. With an
   edit in the way, the branch can then be checked out where it was."
  [dir {:keys [number]} {:keys [branch commit]}]
  (let [ref (branch-ref branch)
        old (commit-at dir ref)]
    (and old
         (or (command/exits-zero? dir (command/git "merge-base" "--is-ancestor" old commit))
             (display/print-error (messages/t :pr/checkout-diverged {:branch branch :n number})))
         ;; Git refuses this for a branch that another worktree has.
         (check-out! dir branch "--")
         ;; Config can apply to one branch only.
         (no-configured-hook? dir)
         ;; Not `git merge`: config can make it squash or commit, and it moves
         ;; whichever branch is checked out.
         (check-out! dir "--detach" (commit-named commit))
         ;; Config can include a file of the PR.
         (no-configured-hook? dir)
         ;; Fails when the branch gained a commit since.
         (command/run-or-report dir (command/git "update-ref" "--no-deref" ref commit old))
         (check-out! dir branch "--"))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} push!
  "Push `dir`'s local branch, which `checkout-pr!` checked out at `head`, to
   the branch of that name in the repository of `pr`, and nothing else,
   whatever git's config says. Returns whether git pushed, after printing
   why when not, as when the local branch lost the commit of `head`, or
   origin's branch is no longer at it."
  [dir pr {:keys [branch commit]}]
  (let [ref  (branch-ref branch)
        url  (when (no-configured-hook? dir) (push-url dir pr))
        tip  (when url (commit-at dir ref))
        sent (and tip
                  ;; The lease turns off git's own check of this.
                  (or (command/exits-zero? dir (command/git "merge-base" "--is-ancestor" commit tip))
                      (display/print-error (messages/t :pr/push-without-head {:branch branch})))
                  (push-to-url! dir url (str (commit-named tip) ":" ref) {:ref ref :commit commit}))]
    (when sent
      ;; Leaves a tracking ref that a fetch moved since.
      (command/exits-zero? dir (command/git "update-ref" "--no-deref" (tracking-ref branch) tip commit)))
    (boolean sent)))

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
  (let [local (branch-ref branch)
        run   #(command/run-or-report dir (apply command/git %&))]
    (when (and (no-configured-hook? dir)
               (push-url dir pr)
               ;; Moves no ref: a tracking ref can point to a branch, and the
               ;; empty refmap keeps out the mappings in the remote's config.
               (run "fetch" "--refmap=" "--no-tags" "--no-recurse-submodules" remote local)
               (or (and (false? fork?)
                        (some #{(str commit "\t" local)} (str/split-lines (str (run "ls-remote" remote local)))))
                   (display/print-error
                    (messages/t :pr/checkout-head-elsewhere {:remote remote :branch branch :n number})))
               (run "update-ref" "--no-deref" (tracking-ref branch) commit)
               (if (command/exits-zero? dir (command/git "show-ref" "--verify" "--quiet" local))
                 (move-branch! dir pr head)
                 (check-out! dir "--no-track" "-b" branch (commit-named commit)))
               (on-branch? dir branch)
               ;; Not `branch --set-upstream-to`: it refuses a clone that
               ;; tracks only its main branch.
               (run "config" (str "branch." branch ".remote") remote)
               (run "config" (str "branch." branch ".merge") local))
      branch)))
