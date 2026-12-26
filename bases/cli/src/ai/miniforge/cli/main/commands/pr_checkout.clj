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
  (second (re-matches #"(?i)(?:(?:https|ssh)://(?:[^@/]+@)?(?:ssh\.)?github\.com(?::\d+)?/|(?:[^@/:]+@)?github\.com:/?)([^/]+/[^/]+?)(?:\.git)?/?" url)))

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

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} checkout-pr!
  "Check out `pr` in `dir` at the commit of `head`, on a local branch named
   for its branch, with that branch on origin as its upstream. Returns the
   branch name, or nil when it could not, after printing why.

   It refuses when origin is not the PR's repository, and when origin's
   branch is not at that commit, as for a fork's PR: a push would then miss
   the PR.

   A local branch of that name moves forward to the commit, files included.
   One with a commit the PR lacks is left as it is."
  [dir {:keys [number] :as pr} {:keys [branch commit]}]
  (let [local    (branch-ref branch)
        tracking (str "refs/remotes/" remote "/" branch)
        run      #(command/run-or-report dir (apply command/git %&))
        yes?     #(command/exits-zero? dir (apply command/git %&))]
    (when (and (no-configured-hook? dir)
               (remote-of-pr? dir pr)
               ;; The empty refmap keeps the mappings in the remote's config
               ;; from moving other branches.
               (run "fetch" "--refmap=" "--no-recurse-submodules" remote (str "+" local ":" tracking))
               (or (= commit (some-> (run "rev-parse" tracking) str/trim))
                   (display/print-error
                    (messages/t :pr/checkout-head-elsewhere {:remote remote :branch branch :n number}))))
      (let [exists? (yes? "show-ref" "--verify" "--quiet" local)]
        (when (and (or (not exists?)
                       (yes? "merge-base" "--is-ancestor" local commit)
                       (display/print-error
                        (messages/t :pr/checkout-diverged {:branch branch :n number})))
                   ;; -B moves the branch and the files, or neither. It drops
                   ;; commits only the branch has, hence the check above.
                   (run "checkout" "--no-recurse-submodules" "--no-track" (if exists? "-B" "-b") branch commit)
                   ;; Not `branch --set-upstream-to`: it refuses a clone that
                   ;; tracks only its main branch.
                   (run "config" (str "branch." branch ".remote") remote)
                   (run "config" (str "branch." branch ".merge") local))
          branch)))))

(defn ^{:stratum 2} push!
  "Push `dir`'s local branch `branch` to the branch of that name in the
   repository of `pr`, and nothing else, whatever git's config says. Returns
   whether git pushed, after printing why when it did not."
  [dir pr branch]
  (let [refspec (str (branch-ref branch) ":" (branch-ref branch))]
    (boolean (and (no-configured-hook? dir)
                  (remote-of-pr? dir pr)
                  (command/run-or-report dir (command/git "push" "--no-recurse-submodules" "--no-follow-tags"
                                                          remote refspec))))))
