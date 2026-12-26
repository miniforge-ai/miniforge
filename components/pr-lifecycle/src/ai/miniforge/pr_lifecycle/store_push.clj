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
(ns ai.miniforge.pr-lifecycle.store-push
  "The push of a commit an agent's work went into, once the fix gates
   passed it. Git reads a store made for the push, holding only objects
   checked against their ids, so it sends what the gates read."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.schema.interface :as schema]
   [babashka.fs :as fs]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} push!
  "Push commit `sha` to origin's branch `branch` by its id, with
   `git-args` (`release/push-commit!`): the remote gets that commit and
   the history its objects name, whatever a local ref, a replace ref, a
   graft, the commit-graph file or a pack bitmap says by then.
   Git reads a store of its own (`fix-head/write-store!`) holding only
   `objects` ([type id], `fix-head/commit-files`' :objects), each read
   and checked again as it is copied there, with the commits `shallow`
   listed as shallow: nothing from the repository's own store and no
   parent of theirs, so a forged object there cannot reach the push. A
   push that needs an object the store lacks fails. The push carries a
   lease on commit `expected`, so origin takes it only while the branch
   is there: one moved or deleted meanwhile is refused. The store is
   deleted afterwards. `before-push`, when given, is called with the store
   made, right before git pushes: a dag/err from it is returned, and
   nothing is pushed.
   Returns dag/ok, or dag/err :push-failed, whose data's :outcome-unknown?
   is true when the push hit its deadline or was interrupted (:timed-out?
   or :interrupted?): it may have reached origin. Either way git and its
   descendants were killed before the store is deleted."
  [{:keys [worktree-path git-env git-args sha branch expected shallow objects before-push]}]
  (let [dir (try+ (str (fs/create-temp-dir {:prefix "miniforge-fix-push-"}))
                  (catch Exception _ nil))]
    (try+
     (if-let [store (when dir (fix-head/write-store! dir worktree-path git-env shallow objects))]
       (dag/when-let-ok [_ (if before-push (before-push) (dag/ok store))]
         (let [push-result (release/push-commit! worktree-path sha branch nil git-args store expected)]
           (if (schema/succeeded? push-result)
             (dag/ok {:commit-sha sha :branch branch})
             (dag/err :push-failed (:error push-result)
                      {:outcome-unknown? (boolean (some push-result [:timed-out? :interrupted?]))}))))
       (dag/err :push-failed (messages/system-t :fix/objects-uncopied) {:outcome-unknown? false}))
     (finally (when dir
                (try+ (fs/delete-tree dir) (catch Exception _ nil)))))))
