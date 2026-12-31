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
(ns ai.miniforge.pr-lifecycle.monitor-loop-cycle
  "One PR's cycle in the PR monitor loop: poll its comments, classify the
   new ones, and route those that ask for something."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.classifier :as classifier]
   [ai.miniforge.pr-lifecycle.messages :as msg]
   [ai.miniforge.pr-lifecycle.monitor-budget :as budget]
   [ai.miniforge.pr-lifecycle.monitor-events :as mevents]
   [ai.miniforge.pr-lifecycle.monitor-handlers :as handlers]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.schema.interface :as schema]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} emit-time-budget-stop!
  [monitor pr-number pr-budget]
  (let [summary (budget/budget-summary pr-budget)]
    (state/emit! monitor (mevents/budget-exhausted pr-number
                                                   (assoc summary :exhausted-by :time-limit)))
    (state/emit! monitor (mevents/escalated pr-number :time-limit
                                            {:budget-summary summary}))))

(defn- ^{:stratum 0} classify-comments
  "Classify `new-comments`. `trusted-authors` (logins) are acted on even
   without an OWNER, MEMBER or COLLABORATOR association; see
   `classifier/classify-comment`."
  [new-comments generate-fn self-author trusted-authors]
  (if (seq new-comments)
    (classifier/classify-comments new-comments
                                  :generate-fn generate-fn
                                  :self-author self-author
                                  :trusted-authors trusted-authors)
    {:change-requests []
     :questions []
     :approvals []
     :bot-comments []
     :untrusted []
     :noise []
     :all []
     :stats {:total 0
             :change-requests 0
             :questions 0
             :approvals 0
             :bot-comments 0
             :untrusted 0
             :noise 0}}))

(defn- ^{:stratum 0} actionable-comments
  [classified]
  (concat (:change-requests classified)
          (:questions classified)))

(defn- ^{:stratum 0} emit-classification-events!
  [monitor pr-number classified]
  (doseq [classification (:all classified)]
    (state/emit! monitor
                 (mevents/comment-received pr-number
                                           (:comment classification)))
    (state/emit! monitor
                 (mevents/comment-classified pr-number
                                             (:comment classification)
                                             {:category (:category classification)
                                              :confidence (:confidence classification)
                                              :method (:method classification)}))))

(defn- ^{:stratum 0} persist-poll-state!
  "Save WATERMARKS, then move the monitor to the merged ones saved, so it is
   past NEW-COMMENTS and what other monitors handled. Returns what
   `poller/save-watermarks!` did; on its anomaly the monitor stays put."
  [monitor pr-number watermarks new-comments]
  (let [logger (get-in @monitor [:config :logger])
        saved  (poller/save-watermarks! watermarks)]
    (if (anomaly/anomaly? saved)
      (when logger
        (log/warn logger :pr-monitor :watermarks/save-failed
                  {:message (:anomaly/message saved)
                   :data {:pr-number pr-number}}))
      (do
        (swap! monitor assoc :watermarks saved)
        (swap! monitor update-in [:evidence :comments-received] + (count new-comments))
        (state/emit! monitor
                     (mevents/poll-completed pr-number
                                             {:new-comment-count (count new-comments)}))))
    saved))

(defn- ^{:stratum 0} time-budget-stop-result
  []
  {:processed    0
   :results      []
   :new-comments 0
   :stopped?     true
   :stop-reason  :time-budget-exhausted})

(defn- ^{:stratum 0} poll-error-result
  [poll-result]
  {:processed    0
   :results      []
   :new-comments 0
   :error        (:error poll-result)})

(defn- ^{:stratum 0} completed-cycle-result
  [new-comments classified results]
  {:processed        (count results)
   :results          results
   :new-comments     (count new-comments)
   :classified-stats (:stats classified)})

(defn- ^{:stratum 0} handle-comment
  "The result of CLASSIFIED's handler. Anything it throws is logged and
   counts as a failed attempt, so the batch's other comments still get
   theirs. An interrupt or a JVM Error is thrown on."
  [monitor {:pr/keys [number] :as pr-info} classified]
  (try+
    (handlers/route-comment monitor pr-info classified)
    (catch Object _
      (some-> (cleanup/fatal-cause (:throwable &throw-context)) cleanup/propagate!)
      (when-let [logger (get-in @monitor [:config :logger])]
        (log/error logger :pr-monitor :handler/threw
                   {:message (msg/system-t :handler/threw {:pr-number number})
                    :data {:pr-number number
                           :comment-id (get-in classified [:comment :comment/id])
                           :error (ex-message (:throwable &throw-context))}}))
      {:success? false :reason :handler-threw})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} handle-batch!
  "Classify a poll's new comments, save the watermarks past them, then
   handle those that ask for something, in turn. A handler pushes commits
   and posts replies, so none runs before the save: comments whose
   position is not on disk would be handled again after a restart. When
   the save fails, the comments stay new and the next poll reads them
   again. Once a handler pushed commit c, the next ones get `pr-info`
   with c as :pr/sha. Any other result leaves the record as it is."
  [monitor {:pr/keys [number] :as pr-info} {:keys [new-comments watermarks]}]
  (let [{:keys [self-author generate-fn trusted-authors]} (:config @monitor)
        classified (classify-comments new-comments generate-fn self-author trusted-authors)
        saved      (persist-poll-state! monitor number watermarks new-comments)]
    (if (anomaly/anomaly? saved)
      (poll-error-result (dag/err :watermarks-unsaved (:anomaly/message saved) {:pr-number number}))
      (let [_       (emit-classification-events! monitor number classified)
            results (first
                     (reduce (fn [[done pr] actionable]
                               (let [{:keys [commit-sha] :as result} (handle-comment monitor pr actionable)]
                                 [(conj done result)
                                  (cond-> pr (and (schema/succeeded? result) commit-sha) (assoc :pr/sha commit-sha))]))
                             [[] pr-info]
                             (actionable-comments classified)))]
        (state/emit! monitor
                     (mevents/cycle-completed number
                                              {:new-comments (count new-comments)
                                               :classified-stats (:stats classified)
                                               :actions-taken (count results)}))
        (completed-cycle-result new-comments classified results)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-cycle
  "Run one poll → classify → route cycle for a single PR.

   Reads `:trusted-authors` from the monitor config: logins whose comments
   are acted on even without an OWNER, MEMBER or COLLABORATOR author
   association (a bot account, say). Everyone else without one is
   classified `:untrusted` and never routed."
  [monitor pr-info]
  (let [{:keys [worktree-path logger]} (:config @monitor)
        pr-number  (:pr/number pr-info)
        watermarks (:watermarks @monitor)
        pr-budget  (state/get-or-create-budget monitor pr-number)]
    (if (budget/time-budget-exhausted? pr-budget)
      (do
        (emit-time-budget-stop! monitor pr-number pr-budget)
        (time-budget-stop-result))
      (let [poll-result (poller/poll-pr-for-new-comments
                         worktree-path pr-number watermarks logger)]
        (if (dag/err? poll-result)
          (poll-error-result poll-result)
          (handle-batch! monitor pr-info (:data poll-result)))))))
