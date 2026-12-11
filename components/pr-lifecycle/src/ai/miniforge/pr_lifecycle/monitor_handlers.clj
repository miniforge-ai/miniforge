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
(ns ai.miniforge.pr-lifecycle.monitor-handlers
  "Comment handlers for the PR monitor loop."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix-loop]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.monitor-budget :as budget]
   [ai.miniforge.pr-lifecycle.monitor-events :as mevents]
   [ai.miniforge.pr-lifecycle.monitor-fix-guard :as fix-guard]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.redaction.interface :as redaction]
   [clojure.set :as set]))

;------------------------------------------------------------------------------ Layer 0

;; Helpers
(defn- ^{:stratum 0} succeeded?
  [result]
  (true? (:success? result)))

(def ^{:stratum 0} ^:private category->action
  "The PR-monitor's action verb for each classified-comment category. The
   closed vocabulary the classify→act decision records."
  {:change-request :fix
   :question       :answer
   :approval       :approve
   :bot-comment    :skip
   :untrusted      :skip
   :noise          :skip})

(defn- ^{:stratum 0} fix-loop-pr
  "The poller's PR map as the fix loop takes it: the PR number under
   :pr/id, the key the fix loop logs and puts on its fix-pushed event."
  [pr-info]
  (set/rename-keys pr-info {:pr/number :pr/id}))

(defn- ^{:stratum 0} stop-unrecorded-attempt!
  "The fix attempt could not be saved to the budget file, so it is not
   started: an attempt that runs unrecorded would escape the hard stop.
   Escalates with the save error."
  [monitor pr-number comment-id save-error]
  (when-let [logger (get-in @monitor [:config :logger])]
    (log/warn logger :pr-monitor :handler/budget-unsaved
              {:message (str "Fix attempt on PR #" pr-number " not started: budget not saved")
               :data {:comment-id comment-id :error (:anomaly/message save-error)}}))
  (state/emit! monitor (mevents/escalated pr-number :budget-unsaved
                                          {:comment-id comment-id
                                           :error (:anomaly/message save-error)}))
  {:success? false :reason :budget-unsaved})

(defn- ^{:stratum 0} stop-exhausted!
  "Escalate a change request whose budget `pr-budget` is exhausted, and skip it."
  [monitor pr-number comment-id pr-budget exhausted]
  (let [logger  (get-in @monitor [:config :logger])
        summary (budget/budget-summary pr-budget)]
    (state/emit! monitor (mevents/budget-exhausted pr-number
                           (assoc summary :exhausted-by exhausted)))
    (state/emit! monitor (mevents/escalated pr-number :budget-exhausted
                           {:comment-id comment-id
                            :budget-summary summary}))
    (when logger
      (log/warn logger :pr-monitor :handler/budget-exhausted
                {:message (str "Budget exhausted for PR #" pr-number ": "
                               (name exhausted))
                 :data summary}))
    {:success? false
     :reason :budget-exhausted
     :exhausted-by exhausted}))

(defn- ^{:stratum 0} reserve-attempt
  "`pr-budget` with attempt `attempt-id` on `comment-id` recorded, or, when
   a limit is already reached, an :exhausted anomaly carrying it."
  [comment-id attempt-id pr-budget]
  (if-let [exhausted (budget/any-budget-exhausted? pr-budget comment-id)]
    (anomaly/anomaly :exhausted
                     (str "Budget exhausted for PR #" (:pr-number pr-budget) ": " (name exhausted))
                     {:budget pr-budget :exhausted-by exhausted})
    (budget/record-fix-attempt pr-budget comment-id attempt-id)))

(defn ^{:stratum 0} handle-question
  "Handle a question comment by generating and posting a reply."
  [monitor pr-info classified-comment]
  (let [{:keys [worktree-path generate-fn logger]} (:config @monitor)
        pr-number (:pr/number pr-info)
        comment (:comment classified-comment)
        comment-id (:comment/id comment)
        body (:comment/body comment)]
    (if-not generate-fn
      (do
        (when logger
          (log/warn logger :pr-monitor :handler/no-generate-fn
                    {:message "Cannot answer question — no generate-fn configured"
                     :data {:pr-number pr-number}}))
        {:success? false :reason :no-generate-fn})
      (let [prompt (str "You are miniforge, an autonomous software development agent. "
                        "A reviewer left this question on a pull request you authored. "
                        "Answer clearly and concisely. Do not make code changes.\n\n"
                        "Question:\n" body "\n\n"
                        "Write only the answer text, no preamble.")
            answer (try
                     (generate-fn prompt)
                     (catch Exception e
                       (when logger
                         (log/error logger :pr-monitor :handler/llm-error
                                    {:message "LLM call failed for question"
                                     :data {:error (.getMessage e)}}))
                       nil))]
        (if answer
          ;; The answer becomes a public PR comment, and an LLM that saw a
          ;; token in its context can repeat it verbatim.
          (let [reply-body (str (redaction/redact answer)
                                "\n\n---\n*Answered by miniforge's autonomous PR monitor.*")
                post-result (poller/post-comment worktree-path pr-number reply-body)]
            (if (dag/ok? post-result)
              (do
                (state/emit! monitor (mevents/question-answered pr-number comment-id))
                (state/emit! monitor (mevents/reply-posted pr-number comment-id
                                                           :question-reply))
                (state/change-budget! monitor pr-number (state/get-or-create-budget monitor pr-number)
                                      #(budget/record-question-answered % comment-id) :retry)
                (swap! monitor update-in [:evidence :questions-answered] conj
                       {:comment-id comment-id :at (java.util.Date.)})
                (swap! monitor update-in [:evidence :comments-addressed] inc)
                (when logger
                  (log/info logger :pr-monitor :handler/question-answered
                            {:message (str "Answered question on PR #" pr-number)
                             :data {:comment-id comment-id}}))
                {:success? true :type :question-answered})
              (do
                (when logger
                  (log/warn logger :pr-monitor :handler/post-failed
                            {:message "Failed to post question answer"
                             :data {:pr-number pr-number}}))
                {:success? false :reason :post-failed})))
          {:success? false :reason :llm-failed})))))

(defn ^{:stratum 0} handle-bot-comment
  "Handle a bot comment. Log and skip."
  [monitor _pr-info classified-comment]
  (let [logger (get-in @monitor [:config :logger])
        comment (:comment classified-comment)]
    (when logger
      (log/debug logger :pr-monitor :handler/bot-comment
                 {:message "Bot comment — skipping"
                  :data {:author (:comment/author comment)}}))
    {:success? true :type :bot-skipped}))

(defn ^{:stratum 0} handle-approval
  "Handle an approval comment. Log and skip."
  [monitor pr-info classified-comment]
  (let [logger (get-in @monitor [:config :logger])
        pr-number (:pr/number pr-info)
        comment (:comment classified-comment)]
    (when logger
      (log/info logger :pr-monitor :handler/approval
                {:message (str "Approval received on PR #" pr-number)
                 :data {:author (:comment/author comment)}}))
    {:success? true :type :approval-noted}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} decision-action
  "Action verb for a classified comment's category; unknown categories → :skip."
  [category]
  (get category->action category :skip))

;; Comment handlers
(defn ^{:stratum 1} handle-change-request
  "Handle a change-request comment by running one fix-loop attempt."
  [monitor pr-info classified-comment]
  (let [{:keys [worktree-path generate-fn logger event-bus] :as config} (:config @monitor)
        pr-number (:pr/number pr-info)
        comment (:comment classified-comment)
        comment-id (:comment/id comment)
        pr-budget (state/get-or-create-budget monitor pr-number)]
    (if-let [exhausted (budget/any-budget-exhausted? pr-budget comment-id)]
      (stop-exhausted! monitor pr-number comment-id pr-budget exhausted)
      (if-let [refusal (fix-guard/fix-refusal config pr-info
                                               (fix-guard/pushed-head @monitor pr-info))]
        refusal
        ;; Checked and recorded against the budget on disk, under its lock:
        ;; another monitor may have spent attempts since this one cached it.
        (let [attempt-id (str (random-uuid))
              reserved   (state/change-budget! monitor pr-number pr-budget
                                               (partial reserve-attempt comment-id attempt-id))]
          (cond
            (= :exhausted (:anomaly/type reserved))
            (let [{:keys [budget exhausted-by]} (:anomaly/data reserved)]
              (stop-exhausted! monitor pr-number comment-id budget exhausted-by))

            (anomaly/anomaly? reserved)
            (stop-unrecorded-attempt! monitor pr-number comment-id reserved)

            :else
            (let [attempt (get-in reserved [:comment-attempts comment-id])
                  _ (state/emit! monitor (mevents/fix-started pr-number comment-id attempt))
                  task {:task/id (random-uuid)
                        :task/type :fix
                        :task/acceptance-criteria
                        [(str "Address review comment: " (:comment/body comment))]}
                  failure-info {:type :review-changes
                                :summary (:comment/body comment)
                                :comments [{:body (:comment/body comment)
                                            :author (:comment/author comment)
                                            :path (:comment/path comment)
                                            :line (:comment/line comment)}]
                                :affected-files (when (:comment/path comment)
                                                  [(:comment/path comment)])
                                ;; The fix loop replies in the comment's review
                                ;; thread; an issue comment has none.
                                :comment-id (when (= :review-comment (:comment/type comment))
                                              comment-id)
                                :parent-pr-number pr-number}
                  ;; The implementer's session reads only
                  ;; :execution/worktree-path; without it the session's
                  ;; context tools and hook root are the process's cwd.
                  context {:logger logger
                           :worktree-path worktree-path
                           :execution/worktree-path worktree-path}
                  fix-result (fix-loop/run-fix-loop
                              task (fix-loop-pr pr-info) failure-info generate-fn context
                              :worktree-path worktree-path
                              :max-attempts 1
                              :event-bus event-bus
                              :auto-resolve-comments true)]
              (if (succeeded? fix-result)
                (let [commit-sha (:commit-sha fix-result)]
                  (state/change-budget! monitor pr-number reserved
                                        #(budget/record-fix-pushed % attempt-id) :retry)
                  (swap! monitor fix-guard/record-pushed-head pr-info commit-sha)
                  (state/emit! monitor (mevents/fix-pushed pr-number comment-id commit-sha))
                  ;; One reply per fix: the fix loop's, in the comment's review
                  ;; thread, or this one on the PR when the fix loop posted none.
                  (when (or (:reply-posted? fix-result)
                            (dag/ok? (poller/post-comment worktree-path pr-number
                                                          (messages/t :monitor/fix-reply
                                                                      {:sha commit-sha}))))
                    (state/emit! monitor (mevents/reply-posted pr-number comment-id
                                                               :fix-reply)))
                  (swap! monitor update-in [:evidence :fixes-pushed] conj
                         {:comment-id comment-id :sha commit-sha :at (java.util.Date.)})
                  (swap! monitor update-in [:evidence :comments-addressed] inc)
                  (when logger
                    (log/info logger :pr-monitor :handler/fix-pushed
                              {:message (str "Fix pushed for comment on PR #" pr-number)
                               :data {:commit-sha commit-sha :attempt attempt}}))
                  {:success? true :commit-sha commit-sha :attempt attempt})
                (do
                  (when logger
                    (log/warn logger :pr-monitor :handler/fix-failed
                              {:message (str "Fix failed for comment on PR #" pr-number)
                               :data {:reason (:reason fix-result) :attempt attempt}}))
                  {:success? false :reason (:reason fix-result) :attempt attempt})))))))))

;------------------------------------------------------------------------------ Layer 2

;; Routing
(defn ^{:stratum 2} route-comment
  "Route a classified comment to the appropriate handler, recording the typed
   classify→act decision first so the choice is one explicit act with provenance
   rather than an inference from which handler ran."
  [monitor pr-info classified]
  (let [category   (:category classified)
        comment-id (get-in classified [:comment :comment/id])]
    (state/emit! monitor
                 (mevents/decision-recorded (:pr/number pr-info) comment-id
                                            (decision-action category)
                                            category (:confidence classified)))
    (case category
      ;; Held from the guard through the push: see fix-guard/with-fix-lock.
      ;; A quarantined or unapproved worktree is refused before the lock runs git.
      :change-request (or (fix-guard/record-refusal (:config @monitor) pr-info)
                          (fix-guard/with-fix-lock (:config @monitor) pr-info
                                                   #(handle-change-request monitor pr-info classified)))
      :question (handle-question monitor pr-info classified)
      :bot-comment (handle-bot-comment monitor pr-info classified)
      :approval (handle-approval monitor pr-info classified)
      :noise {:success? true :type :noise-skipped}
      {:success? true :type :unknown-skipped :category category})))
