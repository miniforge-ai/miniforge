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
(ns ai.miniforge.pr-lifecycle.review-monitor
  "Review and comment monitoring for PRs.

   Polls GitHub for review status and new comments,
   emits events when reviews are submitted or actionable comments added."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.ci-checks :as ci-checks]
   [ai.miniforge.pr-lifecycle.classifier :as classifier]
   [ai.miniforge.pr-lifecycle.events :as events]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.pr-poller :as pr-poller]
   [ai.miniforge.pr-lifecycle.pr-reviews :as pr-reviews]
   [ai.miniforge.logging.interface :as log]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Review status types
(def ^{:stratum 0} review-states
  "Possible review states."
  #{:pending           ; Awaiting reviews
    :approved          ; Required approvals met
    :changes-requested ; Reviewer requested changes
    :commented         ; Review submitted with comments only
    :dismissed})  ; Review was dismissed

;; Review status computation
(defn ^{:stratum 0} parse-review-decision
  "Parse GitHub review decision into our status, or nil when there is none.

   reviewDecision can be: APPROVED, CHANGES_REQUESTED, REVIEW_REQUIRED, or
   empty, which GitHub returns when the base branch requires no review."
  [review-decision]
  (when-not (str/blank? review-decision)
    (case (str/upper-case review-decision)
      "APPROVED" :approved
      "CHANGES_REQUESTED" :changes-requested
      "REVIEW_REQUIRED" :pending
      :pending)))

(defn ^{:stratum 0} compute-review-status
  "Compute overall review status from where each reviewer stands: their
   latest approval, request for changes or dismissal.

   Arguments:
   - reviews: Sequence of review maps with :state :author :submitted-at
   - required-approvals: Number of required approvals

   Returns {:status keyword :approvers [...] :changes-requested-by [...]}"
  [reviews required-approvals]
  (let [standing (group-by :state (pr-reviews/standing-reviews reviews))
        approvers (mapv :author (get standing "APPROVED"))
        requesters (mapv :author (get standing "CHANGES_REQUESTED"))
        status (cond
                 (seq requesters) :changes-requested
                 (>= (count approvers) required-approvals) :approved
                 :else :pending)]
    {:status status
     :approvers approvers
     :changes-requested-by requesters
     :reviews reviews
     :approval-count (count approvers)
     :required-approvals required-approvals}))

(defn- ^{:stratum 0} overall-status
  "The status from GitHub's parsed review `decision` and `standing`, where
   trusted reviewers stand. With no decision the base branch requires no
   review, so trusted approvals decide. Otherwise only GitHub's approval
   approves, since a review's author association can hide write access. It
   vouches for one approval, trusted reviewers for more."
  [decision {:keys [status approval-count required-approvals]}]
  (cond
    (some #{:changes-requested} [decision status]) :changes-requested
    (nil? decision) status
    (and (= :approved decision)
         (>= (max 1 approval-count) required-approvals)) :approved
    :else :pending))

(defn ^{:stratum 0} extract-review-comments
  "Extract actionable comments from reviews.

   Returns sequence of comment maps."
  [reviews]
  (->> reviews
       (filter #(= "CHANGES_REQUESTED" (str/upper-case (or (:state %) ""))))
       (mapcat :comments)
       (map (fn [c]
              {:body (:body c)
               :author (:author c)
               :path (:path c)
               :line (:line c)}))
       vec))

;; Comment tracking
(defn ^{:stratum 0} create-comment-tracker
  "Create a tracker for PR comments.

   Tracks seen comments to detect new ones."
  []
  (atom {:seen-ids #{}
         :comments []}))

(defn ^{:stratum 0} track-comment!
  "Track a comment, returning true if it's new."
  [tracker comment]
  (let [comment-id ((juxt :comment/type :comment/id) comment)
        already-seen? (contains? (:seen-ids @tracker) comment-id)]
    (when-not already-seen?
      (swap! tracker
             (fn [t]
               (-> t
                   (update :seen-ids conj comment-id)
                   (update :comments conj comment)))))
    (not already-seen?)))

(defn ^{:stratum 0} stop-review-monitor
  "Stop a running review monitor."
  [monitor]
  (swap! monitor assoc :running? false))

(defn- ^{:stratum 0} poll-events
  "Events for a poll: a status that became :approved or :changes-requested,
   and each comment in `actionable`."
  [{:keys [dag-id run-id task-id pr-number] prev-status :status} {:keys [status approvers]} actionable]
  (let [became? (fn [s] (and (= s status) (not= s prev-status)))]
    (cond-> []
      (became? :approved)
      (conj (events/review-approved dag-id run-id task-id pr-number approvers))

      (became? :changes-requested)
      (conj (events/review-changes-requested dag-id run-id task-id pr-number actionable))

      :always
      (into (map #(events/comment-actionable dag-id run-id task-id pr-number %)) actionable))))

(defn- ^{:stratum 0} resolve-self-author
  "The login whose comments a poll ignores: the monitor's :self-author, else
   the one gh is signed in as. nil when gh cannot tell."
  [{:keys [self-author worktree-path]}]
  (or self-author (pr-poller/current-github-login worktree-path)))

(defn- ^{:stratum 0} failed-poll
  "The :unknown result of a poll whose gh `results` include an error, or
   that found no login to ignore. Logged when there is a logger."
  [logger pr-number self-author results]
  (let [message (messages/system-t :review/poll-failed)
        errors (into [] (keep :error) results)]
    (when logger
      (log/warn logger :pr-lifecycle :review/poll-failed
                {:message message
                 :data {:pr-number pr-number :errors errors :self-author self-author}}))
    {:status :unknown :error message}))

;; GitHub reads
(defn ^{:stratum 0} get-pr-reviews
  "Get reviews for a PR.

   Returns result with review information."
  [worktree-path pr-number]
  (let [result (ci-checks/run-gh-command
                ["gh" "pr" "view" (str pr-number) "--json"
                 "reviews,reviewDecision"]
                worktree-path)]
    (if (dag/ok? result)
      (dag/ok {:raw (:output (:data result))})
      result)))

(defn ^{:stratum 0} get-pr-comments
  "Get comments on a PR (both review comments and issue comments).

   Returns result with comments."
  [worktree-path pr-number]
  (let [result (ci-checks/run-gh-command
                ["gh" "pr" "view" (str pr-number) "--json"
                 "comments,reviewComments"]
                worktree-path)]
    (if (dag/ok? result)
      (dag/ok {:raw (:output (:data result))})
      result)))

;------------------------------------------------------------------------------ Layer 1

;; Monitoring
(defn ^{:stratum 1} create-review-monitor
  "Create a review monitor for a PR.

   Arguments:
   - dag-id: DAG run ID
   - run-id: Run instance ID
   - task-id: Task ID
   - pr-number: PR number
   - worktree-path: Path to git worktree

   Options:
   - :poll-interval-ms - Polling interval (default 30000)
   - :required-approvals - Number of required approvals (default 1)
   - :event-bus - Event bus for publishing events
   - :self-author - Login whose comments are never acted on (default: gh's)
   - :trusted-authors - Logins that count whatever access GitHub shows

   Returns monitor state atom."
  [dag-id run-id task-id pr-number worktree-path
   & {:keys [poll-interval-ms required-approvals event-bus self-author trusted-authors]
      :or {poll-interval-ms 30000 required-approvals 1}}]
  (atom {:dag-id dag-id
         :run-id run-id
         :task-id task-id
         :pr-number pr-number
         :worktree-path worktree-path
         :poll-interval-ms poll-interval-ms
         :required-approvals required-approvals
         :event-bus event-bus
         :self-author self-author
         :trusted-authors trusted-authors
         :status :pending
         :comment-tracker (create-comment-tracker)
         :started-at nil
         :last-poll nil
         :polls 0
         :running? false}))

(defn ^{:stratum 1} poll-review-status
  "Poll review status once.

   Arguments:
   - monitor: Monitor state atom
   - logger: Optional logger

   Returns {:status keyword :reviews {...} :actionable-comments [...] :events [...]}.
   The comments are those a fix should answer that no earlier poll returned.
   Only those are tracked, so one that asked for nothing is returned once its
   author requests changes. The status is :unknown when the reviews, comments
   or login to ignore could not be read; the next poll reads them again."
  [monitor logger]
  (let [{:keys [pr-number worktree-path required-approvals comment-tracker trusted-authors]} @monitor
        reviews-result (pr-reviews/fetch-pr-reviews worktree-path pr-number)
        comments-result (pr-poller/fetch-pr-comments worktree-path pr-number)
        self-author (resolve-self-author @monitor)]
    (swap! monitor assoc
           :self-author self-author
           :last-poll (java.util.Date.)
           :polls (inc (:polls @monitor 0)))
    (if (or (dag/err? reviews-result) (dag/err? comments-result) (nil? self-author))
      (failed-poll logger pr-number self-author [reviews-result comments-result])
      (let [{:keys [reviews decision]} (:data reviews-result)
            trusted (filterv #(classifier/trusted-author? % trusted-authors) reviews)
            standing (compute-review-status trusted required-approvals)
            status (overall-status (parse-review-decision decision) standing)
            computed (assoc standing :status status)
            comments (into (pr-reviews/review-comments reviews) (:comments (:data comments-result)))
            requests (pr-reviews/change-requests comments (:changes-requested-by computed)
                                                 {:self-author self-author :trusted-authors trusted-authors})
            actionable (filterv #(track-comment! comment-tracker (:comment %)) requests)
            events (poll-events @monitor computed actionable)]
        (swap! monitor assoc :status status :last-review computed)
        (when (and logger (seq events))
          (log/info logger :pr-lifecycle :review/events-generated
                    {:message (messages/system-t :review/events-generated)
                     :data {:pr-number pr-number :event-count (count events)}}))
        {:status status
         :reviews computed
         :actionable-comments actionable
         :events events}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-review-monitor
  "Run the review monitor until approved or changes requested.

   Note: This doesn't necessarily terminate - it runs until
   the controller decides to stop it (e.g., after generating fix).

   Arguments:
   - monitor: Monitor state atom
   - logger: Optional logger

   Options:
   - :on-poll - Callback (fn [poll-result]) after each poll
   - :stop-on-status - Set of statuses that stop monitoring (default #{:approved})

   Returns final status map."
  [monitor logger & {:keys [on-poll stop-on-status]
                     :or {stop-on-status #{:approved}}}]
  (let [{:keys [poll-interval-ms event-bus]} @monitor]

    (swap! monitor assoc :running? true :started-at (java.util.Date.))

    (when logger
      (log/info logger :pr-lifecycle :review/monitor-started
                {:message (messages/system-t :review/monitor-started)
                 :data {:pr-number (:pr-number @monitor)}}))

    (loop []
      (let [poll-result (poll-review-status monitor logger)]

        ;; Call poll callback
        (when on-poll
          (on-poll poll-result))

        ;; Publish events
        (when event-bus
          (doseq [event (:events poll-result)]
            (events/publish! event-bus event logger)))

        (cond
          ;; Stop on specified status
          (contains? stop-on-status (:status poll-result))
          (do
            (swap! monitor assoc :running? false)
            poll-result)

          ;; Monitor stopped externally
          (not (:running? @monitor))
          poll-result

          ;; Continue polling
          :else
          (do
            (Thread/sleep poll-interval-ms)
            (recur)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create a review monitor
  (def monitor
    (create-review-monitor
     (random-uuid) (random-uuid) (random-uuid)
     123 "/path/to/repo"
     :required-approvals 2))

  ;; Poll once
  (poll-review-status monitor nil)

  ;; Compute review status
  (compute-review-status
   [{:author "alice" :state "APPROVED"}
    {:author "bob" :state "CHANGES_REQUESTED"}
    {:author "charlie" :state "APPROVED"}]
   2)
  ; => {:status :changes-requested :approvers [...] ...}

  ;; Parse review decision
  (parse-review-decision "APPROVED")      ; => :approved
  (parse-review-decision "REVIEW_REQUIRED") ; => :pending

  ;; Track comments
  (def tracker (create-comment-tracker))
  (track-comment! tracker {:comment/type :review :comment/id 1})  ; => true (new)
  (track-comment! tracker {:comment/type :review :comment/id 1})  ; => false (seen)

  :leave-this-here)
