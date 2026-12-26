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
   hooks off. A PR can add a hook file, and with a relative `core.hooksPath`
   git would run it during `gh pr checkout` or a plain `git push`. The same
   goes for a program that the repository's own config names by a path, so
   git runs only those that the global or system config names.

   `pr` is what `pr-lifecycle/parse-pr-url` makes of the PR's URL: its
   `:owner`, `:repo` and `:number`. `head` is what `gh-pr-head` returns."
  (:require
   [ai.miniforge.cli.main.commands.pr-checkout.command :as command]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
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

(defn- ^{:stratum 0} plain-name?
  "Whether git takes `branch`, the branch of PR `number`, for a name. It
   reads one that starts with a dash as an option. Prints if not."
  [branch number]
  (or (not (str/starts-with? branch "-"))
      (display/print-error (messages/t :pr/checkout-branch-name {:branch branch :n number}))))

(defn- ^{:stratum 0} commit-named
  "What git takes for the commit `id` alone: a bare id can name a branch."
  [id]
  (str id "^{commit}"))

(defn- ^{:stratum 0} check-out!
  "Run git's checkout with `args` in `dir`. It leaves submodules and ignored
   files alone. Then check what other files or another branch can change:
   which directory `dir` leads to, when it goes through a link, and the
   config. Returns nil, after printing why, when any of this fails."
  [dir & args]
  (let [place (fs/canonicalize dir)]
    (when (command/run-or-report dir (apply command/git "checkout" "--no-recurse-submodules" "--no-overwrite-ignore" args))
      (let [now (fs/canonicalize dir)]
        (if (= place now)
          (command/safe-config? dir)
          (display/print-error (messages/t :pr/checkout-other-directory {:path dir :now now})))))))

(defn- ^{:stratum 0} record!
  "Move `dir`'s record of an origin branch, `ref`, from `old` to `commit`,
   unless a fetch has moved it since."
  [dir ref commit old]
  (command/exits-zero? dir (command/git "update-ref" "--no-deref" ref commit old)))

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

(defn- ^{:stratum 1} at-head?
  "Whether `dir` is on the branch of `head`, at its commit. Prints if not."
  [dir {:keys [branch commit]}]
  (or (= [commit (branch-ref branch)]
         (some-> (command/run-or-report dir (command/git "rev-parse" "HEAD" "--symbolic-full-name" "HEAD"))
                 str/split-lines))
      (display/print-error (messages/t :pr/checkout-moved {:branch branch}))))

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

(defn- ^{:stratum 1} movable?
  "Whether `dir`'s local branch of `head` can be made at the PR's commit, or
   move forward to it. Checks out one that is there, where it is. Prints why
   when the branch cannot move."
  [dir {:keys [number]} {:keys [branch commit]}]
  (let [local (branch-ref branch)
        is?   #(command/exits-zero? dir (apply command/git %&))]
    (cond
      ;; Git would move the branch it points to, or make that one.
      (is? "symbolic-ref" "--quiet" local)
      (display/print-error (messages/t :pr/checkout-alias {:branch branch}))

      (not (is? "show-ref" "--verify" "--quiet" local))
      true

      (not (is? "merge-base" "--is-ancestor" local commit))
      (display/print-error (messages/t :pr/checkout-diverged {:branch branch :n number}))

      ;; Git refuses this for a branch that another worktree has.
      :else
      (check-out! dir branch "--"))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} push!
  "Push `dir`'s local branch, which `checkout-pr!` checked out at `head`, to
   the branch of that name in the repository of `pr`, and nothing else.
   Returns whether git pushed, after printing why when not, as when either
   branch no longer has the commit of `head`."
  [dir pr {:keys [branch commit]}]
  (let [ref  (branch-ref branch)
        url  (when (command/safe-config? dir) (push-url dir pr))
        ;; Unlike `rev-parse`, this finds no tag in the branch's place.
        tip  (when url (some-> (command/run-or-report dir (command/git "show-ref" "--verify" "--hash" ref)) str/trim))
        sent (and tip
                  ;; The lease turns off git's own check of this.
                  (or (command/exits-zero? dir (command/git "merge-base" "--is-ancestor" commit tip))
                      (display/print-error (messages/t :pr/push-without-head {:branch branch})))
                  (push-to-url! dir url (str (commit-named tip) ":" ref) {:ref ref :commit commit}))]
    (when sent (record! dir (tracking-ref branch) tip commit))
    (boolean sent)))

(defn ^{:stratum 2} checkout-pr!
  "Check out `pr` in `dir` at the commit of `head`, on a local branch named
   for its branch, with that branch on origin as its upstream. Returns the
   branch name, or nil when it could not, after printing why.

   It refuses a fork's PR, and one when origin is not its repository or
   origin's branch is not at that commit: a push would then miss the PR.
   It refuses a branch whose name git reads as an option, too.

   A local branch of that name with a commit the PR lacks is left as it is,
   and so is a file in the way, ignored or not."
  [dir {:keys [number] :as pr} {:keys [branch commit fork?] :as head}]
  (let [local (branch-ref branch)
        run   #(command/run-or-report dir (apply command/git %&))
        known (when (and (plain-name? branch number) (command/safe-config? dir) (push-url dir pr))
                (run "for-each-ref" "--format=%(objectname)" (tracking-ref branch)))]
    (when (and known
               ;; Moves no ref: a tracking ref can point to a branch, and the
               ;; empty refmap keeps out the mappings in the remote's config.
               (run "fetch" "--refmap=" "--no-tags" "--no-recurse-submodules" remote local)
               (or (and (false? fork?)
                        (some #{(str commit "\t" local)} (str/split-lines (str (run "ls-remote" remote local)))))
                   (display/print-error
                    (messages/t :pr/checkout-head-elsewhere {:remote remote :branch branch :n number})))
               (movable? dir pr head)
               (check-out! dir "--detach" (commit-named commit))
               ;; Makes the branch or moves it forward. Git refuses to drop a
               ;; commit, or to move a branch that is checked out anywhere.
               (run "fetch" "--no-tags" "--no-recurse-submodules" "." (str commit ":" local))
               (check-out! dir branch "--")
               (at-head? dir head)
               ;; Not `branch --set-upstream-to`: it refuses a clone that
               ;; tracks only its main branch.
               (run "config" (str "branch." branch ".remote") remote)
               (run "config" (str "branch." branch ".merge") local))
      (record! dir (tracking-ref branch) commit (str/trim known))
      branch)))
