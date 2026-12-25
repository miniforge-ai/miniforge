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
  "Cycle machinery for the PR monitor loop: per-PR poll → classify → route.

   Extracted from monitor-loop to keep each namespace under the 3-layer
   stratified-design budget (SL003). monitor-loop imports run-cycle and
   actionable-comments from here; everything else is private."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.classifier :as classifier]
   [ai.miniforge.pr-lifecycle.monitor-budget :as budget]
   [ai.miniforge.pr-lifecycle.monitor-events :as mevents]
   [ai.miniforge.pr-lifecycle.monitor-handlers :as handlers]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} CycleResult
  [:map
   [:processed nat-int?]
   [:results [:vector any?]]
   [:new-comments nat-int?]
   [:stopped? {:optional true} :boolean]
   [:stop-reason {:optional true} keyword?]
   [:error {:optional true} any?]
   [:classified-stats {:optional true} map?]])

(defn- ^{:stratum 0} validate!
  [result-schema value]
  (schema/validate result-schema value))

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

(defn ^{:stratum 0} actionable-comments
  "Return the comments that should be routed to handlers (change requests
   and questions). Public so monitor-loop-test can reach it directly."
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
  [monitor pr-number watermarks new-comments]
  (swap! monitor assoc :watermarks watermarks)
  (poller/save-watermarks! watermarks)
  (swap! monitor update-in [:evidence :comments-received] + (count new-comments))
  (state/emit! monitor
               (mevents/poll-completed pr-number
                                       {:new-comment-count (count new-comments)})))

;------------------------------------------------------------------------------ Layer 1

;; cycle-result is intentionally inlined here (calling validate! directly) to
;; keep this file at 3 layers instead of 4.
(defn ^{:stratum 1} time-budget-stop-result
  "Build a CycleResult representing a time-budget exhaustion stop.
   Public so monitor-loop-test can reach it directly."
  [_pr-number]
  (validate! CycleResult {:processed 0
                          :results []
                          :new-comments 0
                          :stopped? true
                          :stop-reason :time-budget-exhausted}))

(defn- ^{:stratum 1} poll-error-result
  [poll-result]
  (validate! CycleResult {:processed 0
                          :results []
                          :new-comments 0
                          :error (:error poll-result)}))

(defn- ^{:stratum 1} completed-cycle-result
  [new-comments classified results]
  (let [classified-stats (:stats classified)]
    (validate! CycleResult {:processed (count results)
                            :results results
                            :new-comments (count new-comments)
                            :classified-stats classified-stats})))

(defn- ^{:stratum 1} route-actionable-comments
  [monitor pr-info classified]
  (into [] (map #(handlers/route-comment monitor pr-info %))
        (actionable-comments classified)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-cycle
  "Run one poll → classify → route cycle for a single PR.

   Reads `:trusted-authors` from the monitor config: logins whose comments
   are acted on even without an OWNER, MEMBER or COLLABORATOR author
   association (a bot account, say). Everyone else without one is
   classified `:untrusted` and never routed."
  [monitor pr-info]
  (let [{:keys [worktree-path self-author generate-fn logger trusted-authors]} (:config @monitor)
        pr-number  (:pr/number pr-info)
        watermarks (:watermarks @monitor)
        pr-budget  (state/get-or-create-budget monitor pr-number)]
    (if (budget/time-budget-exhausted? pr-budget)
      (do
        (emit-time-budget-stop! monitor pr-number pr-budget)
        (time-budget-stop-result pr-number))
      (let [poll-result (poller/poll-pr-for-new-comments
                         worktree-path pr-number watermarks logger)]
        (if (dag/err? poll-result)
          (poll-error-result poll-result)
          (let [{:keys [new-comments watermarks]} (:data poll-result)
                _          (persist-poll-state! monitor pr-number watermarks new-comments)
                classified (classify-comments new-comments generate-fn self-author
                                              trusted-authors)
                _          (emit-classification-events! monitor pr-number classified)
                results    (route-actionable-comments monitor pr-info classified)]
            (state/emit! monitor
                         (mevents/cycle-completed pr-number
                                                  {:new-comments (count new-comments)
                                                   :classified-stats (:stats classified)
                                                   :actions-taken (count results)}))
            (completed-cycle-result new-comments classified results)))))))
