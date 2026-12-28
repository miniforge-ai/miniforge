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
(ns ai.miniforge.pr-lifecycle.origin-tip
  "The commit a branch names on origin, as origin itself says. Any process
   in the worktree can write a remote-tracking ref or FETCH_HEAD. Origin
   is asked only while the checkout's config lets it (`origin-config`)."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.checkout-config :as checkout-config]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.origin-config :as origin-config]
   [ai.miniforge.release-executor.interface :as release]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fetch!
  "Fetch `branch` from origin under a network call's deadline. No ref moves."
  [worktree-path branch]
  (let [{:keys [exit err]} (release/run-bounded
                            (into ["git"] (concat fix-stage/fix-git-args
                                                  ["fetch" "--no-tags" "--no-recurse-submodules" "--refmap="
                                                   "origin" (fix-stage/branch-ref branch)]))
                            {:dir (str worktree-path)
                             :env (fix-stage/git-env (release/local-git-env) nil)})]
    (if (zero? exit)
      (dag/ok branch)
      (dag/err :fetch-failed (str err)))))

(defn ^{:stratum 0} named
  "dag/ok of the commit `branch` names on origin, or dag/err."
  [worktree-path branch]
  (dag/when-let-ok [_checked (origin-config/checked worktree-path)]
    (let [{:keys [sha error]} (fix-head/remote-tip worktree-path branch)]
      (if sha
        (dag/ok sha)
        (dag/err :remote-tip-unavailable
                 (messages/system-t :origin-tip/unreadable {:branch branch :path worktree-path :error error}))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fetched
  "`named`, once the worktree's repository has that commit."
  [worktree-path branch]
  (dag/when-let-ok [{sha :data} (named worktree-path branch)
                    _checked    (origin-config/checked worktree-path)
                    _fetched    (fetch! worktree-path branch)]
    (fix-stage/git-result worktree-path (checkout-config/own-objects-env) nil "rev-parse" "--verify" (fix-stage/commit-of sha))))

;------------------------------------------------------------------------------ Rich Comment
(comment (fetched "/path/to/worktree" "main"))
