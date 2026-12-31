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
(ns ai.miniforge.pr-lifecycle.controller-state
  "What the PR lifecycle controller's state holds and how it changes: its
   config, its history, its budget of fixes, and its status, which moves
   only as the lifecycle FSM allows."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fsm :as controller-fsm]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} failed-status
  "The status of a lifecycle that ended in a failure."
  :failed)

(defn ^{:stratum 0} iter-budget-result
  "Anomaly-returning iter-budget check.

   Returns `:ok` when `current` < `max-iters`, or a `:conflict`
   anomaly when the iteration budget is exhausted. The anomaly's
   `:anomaly/data` carries `:task-id` and `:iterations`.

   `controller/handle-ci-failure!` and `controller/handle-review-feedback!`
   return this anomaly after recording failure state and history."
  [task-id current max-iters]
  (if (>= current max-iters)
    (anomaly/anomaly :conflict
                     (messages/t :controller/max-fix-iterations-exceeded)
                     {:task-id task-id :iterations current})
    :ok))

(defn ^{:stratum 0} config-map
  "The controller's config: the worktree, the merge policy, and the
   settings taken from its defaults."
  [worktree-path merge-policy controller-defaults]
  {:worktree-path worktree-path
   :merge-policy merge-policy
   :max-fix-iterations (:max-fix-iterations controller-defaults)
   :ci-poll-interval-ms (:ci-poll-interval-ms controller-defaults)
   :review-poll-interval-ms (:review-poll-interval-ms controller-defaults)
   :auto-resolve-comments (:auto-resolve-comments controller-defaults)
   :branch-name-prefix (:branch-name-prefix controller-defaults)})

(defn ^{:stratum 0} add-history!
  "Add an event to controller history."
  [controller event-type data]
  (swap! controller update :history conj
         {:type event-type
          :data data
          :timestamp (java.util.Date.)})
  nil)

(defn ^{:stratum 0} record-head!
  "Record `sha`, a commit this controller pushed to the PR's branch, as
   the PR's head; nil records nothing."
  [controller sha]
  (when sha
    (swap! controller assoc-in [:pr :pr/head-sha] sha))
  nil)

(defn ^{:stratum 0} pushed-head
  "The commit `merge-result`, an `attempt-merge` outcome, says it pushed
   to the PR's branch, or nil: :new-sha of a rebase, :pushed-sha of a
   conflict resolution, and :new-sha of a rebase pushed whose worktree
   could not move to it (:worktree-behind)."
  [merge-result]
  (let [{:keys [rebased? resolved? new-sha pushed-sha]} (:data merge-result)]
    (cond
      (dag/err? merge-result) (when (= :worktree-behind (get-in merge-result [:error :code]))
                                (get-in merge-result [:error :data :new-sha]))
      rebased?                new-sha
      resolved?               pushed-sha)))

(defn ^{:stratum 0} fix-completion-data
  "Create history payload for a completed fix attempt."
  [fix-result]
  (let [status (if (schema/succeeded? fix-result) :succeeded :failed)]
    {:result-status status}))

(defn- ^{:stratum 0} transition-status
  "The controller snapshot with its status moved to `new-status`, or a
   :conflict anomaly when the FSM does not allow the move."
  [controller-state new-status]
  (let [current-status (:status controller-state)
        transition-result (controller-fsm/transition current-status new-status)]
    (if (controller-fsm/succeeded? transition-result)
      (assoc controller-state
             :status (controller-fsm/transition-state transition-result)
             :updated-at (java.util.Date.))
      (anomaly/anomaly :conflict
                       (messages/t :controller/invalid-transition)
                       {:from current-status
                        :to new-status
                        :error (controller-fsm/transition-error-code transition-result)
                        :message (controller-fsm/transition-error-message transition-result)
                        :valid-targets (controller-fsm/valid-targets current-status)}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} update-status!
  "Update controller status using the formal PR lifecycle FSM."
  [controller new-status]
  (loop []
    (let [current-state @controller
          updated-state (transition-status current-state new-status)]
      (if (anomaly/anomaly? updated-state)
        updated-state
        (if (compare-and-set! controller current-state updated-state)
          (:status updated-state)
          (recur))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fail-controller!
  "Mark controller as failed and return a DAG error."
  [controller error-key error-msg]
  (update-status! controller failed-status)
  (dag/err error-key error-msg))
