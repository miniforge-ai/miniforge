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
  "PR checkout and push operations using native git with hooks unconditionally
   disabled via pr-lifecycle/hooks-disabled-git-args.

   Simple vs easy:
   - Simple: three public functions, zero global state; hooks disabled in
     exactly one place (the git! helper); gh used only for read-only lookups;
     checkout policy expressed as a cond with named predicates.
   - Easy: would call `gh pr checkout` directly — one call, but runs all
     git hooks and couples the caller to gh for a mutating operation.

   Layers:
   - Stratum 0: git! helper, branch predicates, gh-pr-cross-repository
   - Stratum 1: checkout-pr!, push!

   State/concurrency: none. All functions operate on a git working directory
   supplied by the caller, who is responsible for serialising concurrent git
   operations in the same worktree.

   Policy — hooks disabled unconditionally: the PR's own .githooks/ trees
   are agent output and must never execute on the host during checkout or push.
   core.hooksPath=/dev/null (embedded in pr-lifecycle/hooks-disabled-git-args)
   overrides any core.hooksPath the clone's config declares."
  (:require
   [babashka.process :as process]
   [clojure.string :as str]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "Run git in `dir` with hooks unconditionally disabled via
   `pr-lifecycle/hooks-disabled-git-args`. Returns {:exit :out :err}.
   This is the single call site for hooks-disabled args; callers pass
   only the git sub-command and its arguments."
  [dir & args]
  (apply process/sh {:dir (str dir)}
         "git" (concat (pr-lifecycle/hooks-disabled-git-args) args)))

(defn ^{:stratum 0} gh-pr-cross-repository
  "Return true when PR `pr-number` in the repo at `dir` originates from a
   fork, false when it is same-repository, nil when gh fails or the
   response is not a recognisable boolean."
  [dir pr-number]
  (try+
   (let [r (process/sh {:dir (str dir)}
                       "gh" "pr" "view" (str pr-number)
                       "--json" "isCrossRepository"
                       "--jq" ".isCrossRepository")]
     (when (zero? (:exit r))
       (case (str/trim (str (:out r "")))
         "true"  true
         "false" false
         nil)))
   (catch Object _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} branch-exists?
  "True when local branch `branch-name` exists in the repo at `dir`."
  [dir branch-name]
  (zero? (:exit (git! dir "rev-parse" "--verify"
                      (str "refs/heads/" branch-name)))))

(defn- ^{:stratum 1} ancestor-of-fetch-head?
  "True when the commit at `ref` is an ancestor of FETCH_HEAD in `dir`.
   A commit that IS FETCH_HEAD (same SHA) is its own ancestor; a branch
   tip that is strictly ahead of FETCH_HEAD is not."
  [dir ref]
  (zero? (:exit (git! dir "merge-base" "--is-ancestor" ref "FETCH_HEAD"))))

(defn ^{:stratum 1} push!
  "Push the current branch with git hooks disabled.
   Returns true on success, false on any failure."
  [dir]
  (try+
   (zero? (:exit (git! dir "push")))
   (catch Object _ false)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} checkout-pr!
  "Fetch `refs/pull/<pr-number>/head` from origin, resolve the head branch
   name via `gh-head-ref-name-fn`, then:

   - If the branch does not exist locally: create it at FETCH_HEAD.
   - If the branch exists and is an ancestor of FETCH_HEAD: fast-forward it.
   - If the branch exists but is NOT an ancestor (diverged): return nil.

   After placing the branch at FETCH_HEAD, checks it out and sets its
   upstream to `origin/<head-branch>`.

   Returns the branch name on success, nil on any failure.

   `gh-head-ref-name-fn` is `(fn [pr-number] branch-or-nil)` so callers
   can stub gh in tests."
  [dir pr-number gh-head-ref-name-fn]
  (try+
   (let [fetch-ref (str "refs/pull/" pr-number "/head")
         fetch-r   (git! dir "fetch" "origin" fetch-ref)]
     (if-not (zero? (:exit fetch-r))
       (do (display/print-error (messages/t :pr/checkout-fetch-failed {:n pr-number}))
           nil)
       (if-let [head-branch (gh-head-ref-name-fn pr-number)]
         (let [exists? (branch-exists? dir head-branch)]
           (cond
             (and exists?
                  (ancestor-of-fetch-head? dir (str "refs/heads/" head-branch)))
             (let [ff (git! dir "update-ref"
                            (str "refs/heads/" head-branch) "FETCH_HEAD")]
               (if-not (zero? (:exit ff))
                 (do (display/print-error (messages/t :pr/checkout-failed {:n pr-number}))
                     nil)
                 (let [co (git! dir "checkout" head-branch)
                       up (when (zero? (:exit co))
                            (git! dir "branch" "--set-upstream-to"
                                  (str "origin/" head-branch) head-branch))]
                   (if (and up (zero? (:exit up)))
                     head-branch
                     (do (display/print-error
                          (messages/t :pr/checkout-failed {:n pr-number}))
                         nil)))))

             exists?
             (do (display/print-error
                  (messages/t :pr/checkout-diverged {:branch head-branch}))
                 nil)

             :else
             (let [br (git! dir "branch" head-branch "FETCH_HEAD")
                   co (when (zero? (:exit br)) (git! dir "checkout" head-branch))
                   up (when (and co (zero? (:exit co)))
                        (git! dir "branch" "--set-upstream-to"
                              (str "origin/" head-branch) head-branch))]
               (if (and up (zero? (:exit up)))
                 head-branch
                 (do (display/print-error
                      (messages/t :pr/checkout-failed {:n pr-number}))
                     nil)))))
         (do (display/print-error (messages/t :pr/checkout-no-head-ref {:n pr-number}))
             nil))))
   (catch Object _
     (display/print-error (messages/t :pr/checkout-failed {:n pr-number}))
     nil)))
