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
   branch and nothing else. Commits that only the worktree holds, such as
   those of a session the fix loop refused, stay there for the operator,
   and the rebase is refused. Git runs as the fix path runs it: no hook
   from the hooks directory, objects read by the id they are stored
   under, and a deadline."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.schema.interface :as schema]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git
  "`fix-stage/git-result` of `args` in `worktree-path`: dag/ok of git's
   trimmed output, or dag/err with its error."
  [worktree-path & args]
  (apply fix-stage/git-result worktree-path (release/local-git-env) nil args))

(defn- ^{:stratum 0} branch-ref
  "The full name of `branch`, which git reads as no option and no path."
  [branch]
  (str "refs/heads/" branch))

(defn- ^{:stratum 0} commit-of
  "Names commit `sha` and nothing else: git takes a bare id for a branch
   when one has that name."
  [sha]
  (str sha "^{commit}"))

(defn- ^{:stratum 0} fetch!
  "Fetch `ref` from origin into FETCH_HEAD, under the deadline of a
   network call rather than a local one."
  [worktree-path ref]
  (let [{:keys [exit err]} (release/run-bounded
                            (into ["git"] (concat fix-stage/fix-git-args
                                                  ["fetch" "--no-tags" "--no-recurse-submodules" "origin" ref]))
                            {:dir (str worktree-path)
                             :env (fix-stage/git-env (release/local-git-env) nil)})]
    (if (zero? exit)
      (dag/ok ref)
      (dag/err :fetch-failed (str err)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} origin-tip
  "dag/ok of the commit `branch` names on origin, while the worktree has
   the branch checked out at that commit, else a dag/err. A worktree on
   another branch is refused too: it is not the pull request's."
  [worktree-path branch]
  (let [{:keys [sha error]} (fix-head/remote-tip worktree-path branch)
        {:keys [head ref]}  (when sha (fix-head/state worktree-path (release/local-git-env) branch))]
    (cond
      error
      (dag/err :remote-tip-unavailable
               (messages/system-t :rebase/tip-unreadable {:branch branch :path worktree-path :error error}))

      (= [sha (branch-ref branch)] [head ref])
      (dag/ok sha)

      :else
      (dag/err :branch-not-at-origin
               (messages/system-t :rebase/not-at-origin
                                  {:branch branch :path worktree-path :tip sha :ref (str ref) :head (str head)})))))

(defn- ^{:stratum 1} base-tip
  "dag/ok of the commit `base-branch` names on origin, fetched."
  [worktree-path base-branch]
  (dag/when-let-ok [_fetched (fetch! worktree-path (branch-ref base-branch))]
    (git worktree-path "rev-parse" "--verify" (commit-of "FETCH_HEAD"))))

(defn- ^{:stratum 1} replayed
  "dag/ok of the commit that replaying `tip`'s commits on `base` ends in,
   with HEAD detached at it and no branch moved: not this one, and none
   that `rebase.updateRefs` would move. A replay that stops is aborted."
  [worktree-path base tip]
  (let [rebase (git worktree-path "-c" "rebase.updateRefs=false" "rebase" (commit-of base) (commit-of tip))]
    (if (dag/ok? rebase)
      (git worktree-path "rev-parse" "--verify" (commit-of "HEAD"))
      (do (git worktree-path "rebase" "--abort")
          (dag/err :rebase-failed (fix-stage/failure-text rebase))))))

(defn- ^{:stratum 1} pushed
  "Push commit `sha` in place of `tip`, which origin's `branch` must still
   name (`release/push-commit!`), from the repository's own objects."
  [worktree-path branch sha tip]
  (dag/when-let-ok
   [{objects :data} (git worktree-path "rev-parse" "--path-format=absolute" "--git-path" "objects")]
   (let [push (release/push-commit! worktree-path sha branch nil git-dir/hooks-disabled-args
                                    {:objects objects} tip)]
     (if (schema/succeeded? push)
       (dag/ok sha)
       (dag/err :push-failed (:error push))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} rebase-pr!
  "Rebase `branch`, a pull request's, onto the tip of `base-branch` on
   origin and push it. The worktree must have the branch checked out at
   origin's tip of it: other commits there were read by no gate. The local
   branch moves only once the push succeeded, so a rebase or a push that
   failed can be tried again. The worktree is on the branch again
   afterwards; if git could not do that, the next call is refused.
   Returns dag/ok {:rebased? true :new-sha sha}, or a dag/err."
  [worktree-path branch base-branch]
  (try+
   (dag/when-let-ok [{tip :data} (origin-tip worktree-path branch)
                     {base :data} (base-tip worktree-path base-branch)]
     (let [result (dag/when-let-ok [{sha :data} (replayed worktree-path base tip)
                                    _pushed (pushed worktree-path branch sha tip)]
                    (git worktree-path "update-ref" (branch-ref branch) sha tip)
                    (dag/ok {:rebased? true :new-sha sha}))]
       (git worktree-path "checkout" "--quiet" branch "--")
       result))
   (catch Exception e
     (dag/err :rebase-failed (fix-stage/error-text e)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (rebase-pr! "/path/to/worktree" "feat/my-feature" "main")
  :leave-this-here)
