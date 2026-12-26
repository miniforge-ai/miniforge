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
(ns ai.miniforge.pr-lifecycle.checked-push
  "Push a commit that holds an agent's work, outside the fix loop. As
   with a fix, the fix gates read the commit itself first, and it is
   pushed by its id."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix-loop]
   [ai.miniforge.pr-lifecycle.fix-objects :as fix-objects]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.git-object :as git-object]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.origin-config :as origin-config]
   [ai.miniforge.pr-lifecycle.store-push :as store-push]
   [ai.miniforge.release-executor.interface :as release]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} push-args
  "The fix path's options, and push.negotiate on, so that git asks origin
   which commits it has. Otherwise git knows of only the tips origin's refs
   name, and when a parent of the commit is no longer a tip there, it looks
   for that parent's files, which the push's store lacks."
  (conj fix-stage/fix-git-args "-c" "push.negotiate=true"))

(defn- ^{:stratum 0} check-origin
  "dag/ok while the config of `worktree-path` lets git run there
   (`origin-config/checked`) and the operator's allows what `push!` needs to
   reach origin, else dag/err."
  [worktree-path]
  (dag/when-let-ok [{found :data} (origin-config/checked worktree-path)
                    _ (origin-config/push-approved worktree-path found)]
    (origin-config/negotiation-approved worktree-path found)))

(defn- ^{:stratum 0} check-parents
  "dag/ok when `parents` are the parents of commit `sha`, in that order,
   read from the commit object; else dag/err :unexpected-parents. A
   commit with others would carry commits the gates did not read."
  [worktree-path git-env sha parents]
  (let [found (:parents (fix-objects/read-commit worktree-path git-env sha))]
    (if (= parents found)
      (dag/ok {:parents found})
      (dag/err :unexpected-parents
               (messages/system-t :checked-push/unexpected-parents
                                  {:expected (str/join ", " parents) :parents (str/join ", " found)})
               {:parents found}))))

(defn- ^{:stratum 0} check-files
  "The files of commit `sha`, measured from its parent `base`, once
   `fix-loop/check-fix` passes them: dag/ok of `fix-head/commit-files`,
   or dag/err :fix-rejected.
   The gates measure those files from their texts at `base`, and the
   checkout from `sha`. From `base` they would also compare each commit
   since then with its first parent, so everything a merge brought in from
   `base` would count as new."
  [worktree-path git-env base sha logger]
  (if-let [{:keys [files base-texts] :as changes} (fix-head/commit-files worktree-path git-env base sha)]
    (dag/when-let-ok [_ (fix-loop/check-fix worktree-path sha git-env {:code/files files} base-texts logger)]
      (dag/ok changes))
    (fix-loop/unreadable-commit sha)))

(defn- ^{:stratum 0} left-in-place
  "The failed `result` of checking or pushing commit `sha`, its message
   naming the commit, which stays in `worktree-path` for the operator."
  [worktree-path sha {{:keys [code data]} :error :as result}]
  (dag/err code
           (messages/system-t :checked-push/left-in-place
                              {:sha sha :path worktree-path :error (fix-stage/failure-text result)})
           data))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} push!
  "Push commit `sha` to origin's branch `branch`, once its parents are
   `parents`, in that order, and its files pass the fix gates. The gates
   measure from `base`, one of the parents, so they read what the commit
   adds to it. The push (`store-push/push!`) takes effect only while
   origin's branch is at commit `expected`. A commit that is refused, or
   whose push fails, stays in `worktree-path`. No gate runs, and nothing
   is pushed, unless `check-origin` allows it.
   Returns dag/ok {:commit-sha :branch}, or dag/err :git-program-refused,
   :unexpected-parents, :fix-rejected or :push-failed."
  [{:keys [worktree-path sha parents base branch expected logger]}]
  (let [env    (release/local-git-env)
        pushed (dag/when-let-ok [_               (check-origin worktree-path)
                                 _               (check-parents worktree-path env sha parents)
                                 {changes :data} (check-files worktree-path env base sha logger)
                                 ;; Again: a process at work there can change the config while the gates run.
                                 _               (check-origin worktree-path)]
                 (let [other-parents (map #(vector git-object/commit-type-name %) (remove #{base} parents))
                       objects       (into (:objects changes) other-parents)]
                   (store-push/push! {:worktree-path worktree-path
                                      :git-env       env
                                      :git-args      push-args
                                      :sha           sha
                                      :branch        branch
                                      :expected      expected
                                      :shallow       parents
                                      :objects       objects
                                      ;; And once more: making the store takes time too.
                                      :before-push   (partial check-origin worktree-path)})))]
    (if (dag/ok? pushed)
      pushed
      (left-in-place worktree-path sha pushed))))
