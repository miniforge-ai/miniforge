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
   `:owner`, `:repo` and `:number`."
  (:require
   [ai.miniforge.cli.main.commands.pr-checkout.command :as command]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private remote
  "The remote a PR is fetched from and pushed to."
  "origin")

(defn- ^{:stratum 0} repository
  "The GitHub repository of `pr`, as `owner/repo`."
  [{:keys [owner repo]}]
  (str owner "/" repo))

(defn- ^{:stratum 0} url-repository
  "The last two names in the remote URL `url`, as `owner/repo`."
  [url]
  (second (re-find #"([^/:]+/[^/]+?)(?:\.git)?/?$" url)))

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

(defn- ^{:stratum 1} ask-gh
  "gh's answer for `field` of `pr`, or nil after printing its error. The
   repository is given in full, so GH_REPO, GH_HOST and the remotes at
   `dir` do not choose another."
  [dir pr field]
  (some-> (command/run-or-report dir ["gh" "pr" "view" (str (:number pr))
                                      "--repo" (str "github.com/" (repository pr))
                                      "--json" field "--jq" (str "." field)])
          str/trim))

(defn- ^{:stratum 1} remote-of-pr?
  "Whether each URL that `dir` fetches from and pushes to as `remote` names
   the repository of `pr`, in any case, as on GitHub. Prints an error when
   not."
  [dir pr]
  (let [urls  #(some-> (command/run-or-report dir (apply command/git "remote" "get-url" "--all" %&))
                       str/split-lines)
        named (map url-repository (concat (urls remote) (urls "--push" remote)))]
    (if (and (seq named) (every? #(.equalsIgnoreCase (repository pr) (str %)) named))
      true
      (display/print-error
       (messages/t :pr/checkout-other-remote {:remote remote :repository (repository pr)})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} gh-pr-cross-repository
  "Whether the head branch of `pr` is in another repository (a fork's PR),
   as gh tells it: true, false, or nil when gh fails or answers neither."
  [dir pr]
  (get {"true" true "false" false} (ask-gh dir pr "isCrossRepository")))

(defn ^{:stratum 2} gh-pr-head-branch
  "The head branch of `pr`, as gh names it, or nil when gh fails or names
   none."
  [dir pr]
  (not-empty (ask-gh dir pr "headRefName")))

(defn ^{:stratum 2} checkout-pr!
  "Check out `pr` in `dir` on a local branch named for its head branch
   `branch`, with that branch on origin as its upstream. Returns the branch
   name, or nil when it could not, after printing why.

   It refuses when origin is not the PR's repository, and when origin's
   branch is not at the PR's head, as for a fork's PR: a push would then
   miss the PR.

   A local branch of that name moves forward to the PR's head, files
   included. One with a commit the PR's head lacks is left as it is:
   `git merge --ff-only` calls a branch that is ahead up to date, and a
   push would publish that commit."
  [dir {:keys [number] :as pr} branch]
  (let [local    (branch-ref branch)
        tracking (str "refs/remotes/" remote "/" branch)
        run      #(command/run-or-report dir (apply command/git %&))
        yes?     #(command/exits-zero? dir (apply command/git %&))]
    (when (and (no-configured-hook? dir)
               (remote-of-pr? dir pr)
               (run "fetch" remote (str "refs/pull/" number "/head") (str "+" local ":" tracking))
               (or (some->> (run "rev-parse" "FETCH_HEAD" tracking) str/split-lines (apply =))
                   (display/print-error
                    (messages/t :pr/checkout-head-elsewhere {:remote remote :branch branch :n number})))
               (cond
                 (not (yes? "show-ref" "--verify" "--quiet" local))
                 (run "checkout" "--no-track" "-b" branch tracking)

                 (yes? "merge-base" "--is-ancestor" local tracking)
                 (and (run "checkout" branch "--")
                      (run "merge" "--ff-only" tracking))

                 :else
                 (display/print-error
                  (messages/t :pr/checkout-diverged {:branch branch :n number})))
               ;; Not `branch --set-upstream-to`: it refuses a clone that
               ;; tracks only its main branch.
               (run "config" (str "branch." branch ".remote") remote)
               (run "config" (str "branch." branch ".merge") local))
      branch)))

(defn ^{:stratum 2} push!
  "Push `dir`'s local branch `branch` to the branch of that name in the
   repository of `pr`, whatever `push.default` or `remote.pushDefault` say.
   Returns whether git pushed, after printing why when it did not."
  [dir pr branch]
  (let [refspec (str (branch-ref branch) ":" (branch-ref branch))]
    (boolean (and (no-configured-hook? dir)
                  (remote-of-pr? dir pr)
                  (command/run-or-report dir (command/git "push" remote refspec))))))
