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
(ns ai.miniforge.pr-lifecycle.events
  "PR lifecycle events.

   Events are the communication mechanism between the PR controller
   and the DAG scheduler. Each event represents a state change in the
   PR lifecycle that the scheduler needs to react to."
  (:require
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.messages :as msg]
   [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

;; Event types
(def ^{:stratum 0} event-types
  "Valid PR lifecycle event types."
  #{:pr/opened           ; PR successfully created
    :pr/ci-passed        ; CI checks passed
    :pr/ci-failed        ; CI checks failed
    :pr/review-approved  ; Required approvals received
    :pr/review-changes-requested ; Reviewer requested changes
    :pr/comment-actionable ; Actionable comment added
    :pr/merged           ; PR successfully merged
    :pr/closed           ; PR closed without merge
    :pr/rebase-needed    ; Base branch moved, rebase required
    :pr/conflict         ; Merge conflict detected
    :pr/fix-pushed})  ; Fix commit pushed

;; Event constructors
(defn ^{:stratum 0} create-event
  "Create a PR lifecycle event.

   Arguments:
   - type: Event type keyword (from event-types)
   - data: Event-specific data

   Required data keys:
   - :dag/id - DAG run ID
   - :run/id - Run instance ID
   - :task/id - Task ID
   - :pr/id - PR identifier (number or ID)

   Optional data keys:
   - :pr/url - PR URL
   - :pr/sha - Current HEAD SHA
   - :ci/logs - CI log summary (for failures)
   - :review/comments - Review comments (for changes requested)
   - :error - Error details"
  [type data]
  (merge
   {:event/id (random-uuid)
    :event/type type
    :event/timestamp (java.util.Date.)}
   data))

;; Event channel/bus
(defn ^{:stratum 0} create-event-bus
  "Create an event bus for publishing and subscribing to events.

   Returns an atom containing:
   - :events - Vector of all events
   - :subscribers - Map of subscriber-id -> callback fn
   - :filters - Map of subscriber-id -> filter fn"
  []
  (atom {:events []
         :subscribers {}
         :filters {}}))

;; Plain `try`, a deliberate exception to rule 211, as in the event stream's
;; `deliver-to-subscriber!`: a subscriber can throw anything, and `try+`
;; never returns from an exception whose causes form a cycle.
(defn- ^{:stratum 0} notify!
  "Call CALLBACK with EVENT when FILTER-FN accepts it. Anything either of
   them throws is logged, so a broken subscriber fails neither the publisher
   nor the other subscribers. An interrupt or a JVM Error is thrown on."
  [sub-id callback filter-fn event logger]
  (try
    (when (filter-fn event)
      (callback event))
    (catch Throwable e
      (some-> (cleanup/fatal-cause e) cleanup/propagate!)
      (when logger
        (log/error logger :pr-lifecycle :event/callback-error
                   {:message (msg/system-t :event/subscriber-failed {})
                    :data {:subscriber-id sub-id
                           :event-type (:event/type event)
                           :error (ex-message e)}})))))

(defn ^{:stratum 0} subscribe!
  "Subscribe to events on the event bus.

   Arguments:
   - event-bus: The event bus atom
   - subscriber-id: Unique identifier for this subscriber
   - callback: Function (fn [event] ...) called for matching events
   - filter-fn: Optional predicate (fn [event] bool) to filter events

   Returns subscriber-id."
  ([event-bus subscriber-id callback]
   (subscribe! event-bus subscriber-id callback (constantly true)))
  ([event-bus subscriber-id callback filter-fn]
   (swap! event-bus
          (fn [bus]
            (-> bus
                (assoc-in [:subscribers subscriber-id] callback)
                (assoc-in [:filters subscriber-id] filter-fn))))
   subscriber-id))

(defn ^{:stratum 0} unsubscribe!
  "Unsubscribe from events."
  [event-bus subscriber-id]
  (swap! event-bus
         (fn [bus]
           (-> bus
               (update :subscribers dissoc subscriber-id)
               (update :filters dissoc subscriber-id))))
  nil)

(defn ^{:stratum 0} events-for-task
  "Get all events for a specific task."
  [event-bus task-id]
  (->> (:events @event-bus)
       (filter #(= task-id (:task/id %)))
       vec))

(defn ^{:stratum 0} events-for-pr
  "Get all events for a specific PR."
  [event-bus pr-id]
  (->> (:events @event-bus)
       (filter #(= pr-id (:pr/id %)))
       vec))

(defn ^{:stratum 0} latest-event
  "Get the most recent event matching a predicate."
  [event-bus pred]
  (->> (:events @event-bus)
       (filter pred)
       last))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} publish!
  "Publish an event to the event bus.
   Notifies all subscribers whose filters match."
  [event-bus event logger]
  (let [{:keys [subscribers filters]} @event-bus]
    ;; Add to event log
    (swap! event-bus update :events conj event)
    ;; Notify matching subscribers
    (doseq [[sub-id callback] subscribers]
      (notify! sub-id callback (get filters sub-id (constantly true)) event logger))
    (when logger
      (log/debug logger :pr-lifecycle :event/published
                 {:message "Event published"
                  :data {:event-type (:event/type event)
                         :task-id (:task/id event)
                         :subscriber-count (count subscribers)}}))
    event))

(defn ^{:stratum 1} pr-opened
  [dag-id run-id task-id pr-id pr-url branch sha]
  (create-event :pr/opened
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :pr/url pr-url
                 :pr/branch branch
                 :pr/sha sha}))

(defn ^{:stratum 1} ci-passed
  [dag-id run-id task-id pr-id sha]
  (create-event :pr/ci-passed
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :pr/sha sha}))

(defn ^{:stratum 1} ci-failed
  [dag-id run-id task-id pr-id sha logs]
  (create-event :pr/ci-failed
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :pr/sha sha
                 :ci/logs logs}))

(defn ^{:stratum 1} review-approved
  [dag-id run-id task-id pr-id approvers]
  (create-event :pr/review-approved
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :review/approvers approvers}))

(defn ^{:stratum 1} review-changes-requested
  [dag-id run-id task-id pr-id comments]
  (create-event :pr/review-changes-requested
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :review/comments comments}))

(defn ^{:stratum 1} comment-actionable
  [dag-id run-id task-id pr-id comment-data]
  (create-event :pr/comment-actionable
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :comment comment-data}))

(defn ^{:stratum 1} merged
  "Create a merged event.

   `labels` is an optional set of strings — the GitHub-native label
   names attached to the PR at merge time. Carrying them here lets
   downstream watchers (e.g. the pr-label-actions M2 brick) match
   without re-querying GitHub. The 5-arity preserves backward
   compatibility for callers that don't have label data on hand;
   they default to an empty set."
  ([dag-id run-id task-id pr-id merge-sha]
   (merged dag-id run-id task-id pr-id merge-sha #{}))
  ([dag-id run-id task-id pr-id merge-sha labels]
   (create-event :pr/merged
                 {:dag/id dag-id
                  :run/id run-id
                  :task/id task-id
                  :pr/id pr-id
                  :pr/merge-sha merge-sha
                  :pr/labels (set labels)})))

(defn ^{:stratum 1} closed
  "Create a closed (without merge) event."
  [dag-id run-id task-id pr-id reason]
  (create-event :pr/closed
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :close/reason reason}))

(defn ^{:stratum 1} rebase-needed
  [dag-id run-id task-id pr-id base-sha]
  (create-event :pr/rebase-needed
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :pr/base-sha base-sha}))

(defn ^{:stratum 1} conflict
  "Create a conflict detected event."
  [dag-id run-id task-id pr-id conflicting-files]
  (create-event :pr/conflict
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :conflict/files conflicting-files}))

(defn ^{:stratum 1} fix-pushed
  [dag-id run-id task-id pr-id sha fix-type]
  (create-event :pr/fix-pushed
                {:dag/id dag-id
                 :run/id run-id
                 :task/id task-id
                 :pr/id pr-id
                 :pr/sha sha
                 :fix/type fix-type}))  ; :ci-fix :review-fix :conflict-fix

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create events
  (def dag-id (random-uuid))
  (def run-id (random-uuid))
  (def task-id (random-uuid))

  (def opened-event
    (pr-opened dag-id run-id task-id 123 "https://github.com/foo/bar/pull/123"
               "feat/my-feature" "abc123"))

  (:event/type opened-event)  ; => :pr/opened

  (def failed-event
    (ci-failed dag-id run-id task-id 123 "abc123"
               "Test failed: foo_test.clj line 42"))

  ;; Event bus
  (def bus (create-event-bus))

  ;; Subscribe to CI events
  (subscribe! bus :ci-monitor
              (fn [event] (println "CI event:" (:event/type event)))
              (fn [event] (#{:pr/ci-passed :pr/ci-failed} (:event/type event))))

  ;; Publish events
  (publish! bus opened-event nil)  ; Not delivered (filtered out)
  (publish! bus failed-event nil)  ; Delivered to :ci-monitor

  ;; Query events
  (events-for-task bus task-id)
  (events-for-pr bus 123)

  :leave-this-here)
