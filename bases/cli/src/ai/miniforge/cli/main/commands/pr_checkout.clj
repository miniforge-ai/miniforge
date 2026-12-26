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
   `git push`. gh is used only to look things up."
  (:require
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [babashka.process :as process]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private remote
  "The remote a PR is fetched from and pushed to."
  "origin")

(defn- ^{:stratum 0} git
  "The command line that runs git with `args` and hooks off."
  [& args]
  (into ["git"] cat [pr-lifecycle/hooks-disabled-git-args args]))

(defn- ^{:stratum 0} run-command
  "Run `command`, a vector, in `dir` and return its `:exit`, `:out` and
   `:err`. When it cannot start, `:exit` is nil and `:err` says why."
  [dir command]
  (try+
   (apply process/sh {:dir (str dir)} command)
   (catch java.io.IOException e
     {:exit nil :out "" :err (ex-message e)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exits-zero?
  "Whether `command` exits 0 in `dir`, for a git command that answers a
   question with its exit code."
  [dir command]
  (= 0 (:exit (run-command dir command))))

(defn- ^{:stratum 1} run-or-report
  "What `command` prints in `dir` when it exits 0. Otherwise prints its
   error and returns nil."
  [dir command]
  (let [{:keys [exit out err]} (run-command dir command)]
    (if (= 0 exit)
      out
      (do (display/print-error
           (messages/t :pr/command-failed {:program (first command)
                                           :error   (str/trim (str err out))}))
          nil))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} gh-pr-cross-repository
  "Whether the head branch of PR `pr-number` of the repository at `dir` is
   in another repository (a fork's PR), as gh tells it: true, false, or nil
   when gh fails or answers neither."
  [dir pr-number]
  (when-let [answer (run-or-report dir ["gh" "pr" "view" (str pr-number)
                                        "--json" "isCrossRepository"
                                        "--jq" ".isCrossRepository"])]
    (get {"true" true "false" false} (str/trim answer))))

(defn ^{:stratum 2} checkout-pr!
  "Check out PR `pr-number` in `dir` on a local branch named for the PR's
   head branch, with that branch on origin as its upstream. Returns the
   branch name, or nil when it could not, after printing why.

   `gh-head-ref-name-fn` gives the PR's head branch for its number, or nil.
   The PR must not be a fork's: its branch is not on origin.

   A local branch of that name moves forward to the PR's head, files
   included. One with a commit the PR's head lacks is left as it is:
   `git merge --ff-only` calls a branch that is ahead up to date, and a
   push would publish that commit."
  [dir pr-number gh-head-ref-name-fn]
  (if-let [branch (gh-head-ref-name-fn pr-number)]
    (let [local    (str "refs/heads/" branch)
          tracking (str "refs/remotes/" remote "/" branch)
          run      #(run-or-report dir (apply git %&))
          yes?     #(exits-zero? dir (apply git %&))]
      (when (and (run "fetch" remote (str "+refs/pull/" pr-number "/head:" tracking))
                 (cond
                   (not (yes? "show-ref" "--verify" "--quiet" local))
                   (run "checkout" "--no-track" "-b" branch tracking)

                   (yes? "merge-base" "--is-ancestor" local tracking)
                   (and (run "checkout" branch "--")
                        (run "merge" "--ff-only" tracking))

                   :else
                   (display/print-error
                    (messages/t :pr/checkout-diverged {:branch branch :n pr-number})))
                 (run "config" (str "branch." branch ".remote") remote)
                 (run "config" (str "branch." branch ".merge") local))
        branch))
    (display/print-error (messages/t :pr/checkout-no-head-ref {:n pr-number}))))

(defn ^{:stratum 2} push!
  "Run `git push` in `dir` with hooks off. Returns whether git pushed,
   after printing its error when it did not."
  [dir]
  (some? (run-or-report dir (git "push"))))
