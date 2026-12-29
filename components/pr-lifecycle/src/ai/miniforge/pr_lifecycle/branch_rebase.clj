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
(ns ai.miniforge.pr-lifecycle.branch-rebase
  "Rebase a pull request's branch that is behind its base, and push it.
   No gate reads what a rebase pushes, so it replays origin's tip of the
   branch and nothing else, in a repository of its own
   (`branch-rebase.replay`). Commits that only the worktree holds, such
   as those of a session the fix loop refused, stay there for the
   operator, and the rebase is refused. Git runs as the fix path runs it:
   no hook, objects read by the id they are stored under, and a deadline.
   It runs no program that the repository's own config names
   (`branch-rebase.checkout-config`) or picks by a remote's address
   (`branch-rebase.origin-config`), a hook of a local origin included."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.branch-rebase.checkout-config :as checkout-config]
   [ai.miniforge.pr-lifecycle.branch-rebase.origin-config :as origin-config]
   [ai.miniforge.pr-lifecycle.branch-rebase.replay :as replay]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.schema.interface :as schema]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fetch!
  "Fetch `ref` from origin under a network call's deadline. No ref moves."
  [worktree-path ref]
  (let [{:keys [exit err]} (release/run-bounded
                            (into ["git"] (concat fix-stage/fix-git-args
                                                  ["fetch" "--no-tags" "--no-recurse-submodules" "--refmap=" "origin" ref]))
                            {:dir (str worktree-path)
                             :env (fix-stage/git-env (release/local-git-env) nil)})]
    (if (zero? exit)
      (dag/ok ref)
      (dag/err :fetch-failed (str err)))))

(defn- ^{:stratum 0} remote-tip
  "dag/ok of the commit `branch` names on origin, or dag/err."
  [worktree-path branch]
  (dag/when-let-ok [_checked (origin-config/checked worktree-path)]
    (let [{:keys [sha error]} (fix-head/remote-tip worktree-path branch)]
      (if sha
        (dag/ok sha)
        (dag/err :remote-tip-unavailable
                 (messages/system-t :rebase/tip-unreadable {:branch branch :path worktree-path :error error}))))))

(defn- ^{:stratum 0} at-origin
  "dag/ok while the worktree has `branch` checked out at commit `sha`,
   which origin has there, else a dag/err. A worktree on another branch is
   refused too: it is not the pull request's."
  [worktree-path branch sha]
  (let [{:keys [head ref]} (fix-head/state worktree-path (checkout-config/own-objects-env) branch)]
    (if (= [sha (replay/branch-ref branch)] [head ref])
      (dag/ok sha)
      (dag/err :branch-not-at-origin
               (messages/system-t :rebase/not-at-origin
                                  {:branch branch :path worktree-path :tip sha :ref (str ref) :head (str head)})))))

(defn- ^{:stratum 0} move-files!
  "Move the worktree's index and files from commit `tip` to commit `sha`,
   with git's own `options`: dag/ok, or dag/err with nothing moved when a
   local change or an untracked file is in the way."
  [worktree-path tip sha & options]
  ;; Without the refresh, a file with a new date reads as a changed one.
  (replay/checkout-git worktree-path "update-index" "-q" "--refresh")
  (apply replay/checkout-git worktree-path
         (concat ["read-tree" "-m" "-u" "--no-recurse-submodules"] options [(replay/commit-of tip) (replay/commit-of sha)])))

(defn- ^{:stratum 0} pushed
  "Push commit `sha` in place of `tip`, which origin's `branch` must still
   name (`release/push-commit!`), from the repository's own objects."
  [worktree-path branch sha tip]
  (dag/when-let-ok
   [{objects :data} (replay/git worktree-path "rev-parse" "--path-format=absolute" "--git-path" "objects")
    {found :data} (origin-config/checked worktree-path)
    _approved (origin-config/push-approved worktree-path found)]
   ;; To negotiate, a push starts a fetch, for which git rewrites origin's address once more.
    (let [push (release/push-commit! worktree-path sha branch nil (conj git-dir/hooks-disabled-args "-c" "push.negotiate=false")
                                     {:objects objects} tip)]
      (if (schema/succeeded? push)
        (dag/ok sha)
        (dag/err :push-failed (:error push)
                 {:new-sha sha :outcome-unknown? (boolean (some push [:timed-out? :interrupted?]))})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} base-tip
  "dag/ok of the commit origin says `base-branch` names, fetched. It is
   not read from FETCH_HEAD, which any process in the worktree can write."
  [worktree-path base-branch]
  (dag/when-let-ok [{sha :data} (remote-tip worktree-path base-branch)
                    _checked (origin-config/checked worktree-path)
                    _fetched (fetch! worktree-path (replay/branch-ref base-branch))]
    (replay/git worktree-path "rev-parse" "--verify" (replay/commit-of sha))))

(defn- ^{:stratum 1} replayed
  "dag/ok of the commit that replaying `tip`'s commits on `base` ends in
   (`replay/commits!`), when the worktree's files can move to it. Nothing
   in the worktree has moved yet."
  [worktree-path base tip]
  (let [result (dag/when-let-ok [{sha :data} (replay/commits! worktree-path base tip)
                                 _fits (move-files! worktree-path tip sha "--dry-run")]
                 (dag/ok sha))]
    (if (dag/ok? result)
      result
      (dag/err :rebase-failed (fix-stage/failure-text result)))))

(defn- ^{:stratum 1} caught-up
  "Move the worktree's `branch`, then its files, from `tip` to `sha`,
   which origin has now. Only `branch` itself moves, and only while it
   names `tip`: a symbolic ref put in its place is not followed. The files
   move only while the worktree still has the branch checked out."
  [worktree-path branch tip sha]
  (let [moved (try+
                (dag/when-let-ok [_branch (replay/checkout-git worktree-path "update-ref" "--no-deref"
                                                               (replay/branch-ref branch) sha tip)
                                  _still (at-origin worktree-path branch sha)]
                  (move-files! worktree-path tip sha))
                (catch Exception e (dag/err :git-failed (fix-stage/error-text e))))]
    (if (dag/ok? moved)
      (dag/ok {:rebased? true :new-sha sha})
      (dag/err :worktree-behind
               (messages/system-t :rebase/worktree-behind
                                  {:branch branch :path worktree-path :sha sha :error (fix-stage/failure-text moved)})
               {:new-sha sha}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} rebase-pr!
  "Rebase `branch`, a pull request's, onto the tip of `base-branch` on
   origin and push it. The worktree must have the branch checked out at
   origin's tip of it: other commits there were read by no gate. The
   worktree moves only once the push succeeded, so a rebase or a push that
   failed can be tried again.
   Returns dag/ok {:rebased? true :new-sha sha}, or a dag/err. The data of
   :worktree-behind has as :new-sha the commit that origin has now, and
   the worktree could not follow. The data of :push-failed has the commit
   too when :outcome-unknown? is true: origin may have it."
  [worktree-path branch base-branch]
  (try+
    (dag/when-let-ok [{tip :data} (remote-tip worktree-path branch)
                      _checked-out (at-origin worktree-path branch tip)
                      {base :data} (base-tip worktree-path base-branch)
                      {sha :data} (replayed worktree-path base tip)
                      _pushed (pushed worktree-path branch sha tip)]
      (caught-up worktree-path branch tip sha))
    (catch Exception e
      (dag/err :rebase-failed (fix-stage/error-text e)))))

;------------------------------------------------------------------------------ Rich Comment
(comment (rebase-pr! "/path/to/worktree" "feat/my-feature" "main"))
