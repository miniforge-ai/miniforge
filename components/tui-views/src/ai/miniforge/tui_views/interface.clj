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
(ns ai.miniforge.tui-views.interface
  "Public API for the TUI views component.

   Provides the top-level entry points to start and stop the miniforge TUI.
   Wires together the tui-engine (rendering) with domain data (event stream)."
  (:require
   [clojure.java.browse :as browse]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.coerce.interface :as coerce]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.supervisory-state.interface :as supervisory]
   [ai.miniforge.tui-engine.interface :as tui]
   [ai.miniforge.tui-views.model :as model]
   [ai.miniforge.tui-views.effect :as effect]
   [ai.miniforge.tui-views.msg :as msg]
   [ai.miniforge.tui-views.messages :as tr]
   [ai.miniforge.tui-views.update :as update]
   [ai.miniforge.tui-views.view :as view]
   [ai.miniforge.tui-views.subscription :as subscription]
   [ai.miniforge.tui-views.file-subscription :as file-subscription]
   [ai.miniforge.tui-views.persistence :as persistence]
   [ai.miniforge.tui-views.persistence.pr :as persistence-pr]
   [ai.miniforge.tui-views.persistence.pr-cache :as pr-cache]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [ai.miniforge.pr-train.interface :as pr-train]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.tui-views.persistence.github :as github]
   [ai.miniforge.tui-views.prompts :as prompts]))

;------------------------------------------------------------------------------ Layer 0

;; Side-effect handlers — each returns [msg-type payload] or nil
(def ^{:stratum 0} ^:private fallback-operator-principal
  "Stamped on interventions when the OS account is unreadable — an
   explicit placeholder beats a nil actor on the audit stream."
  "tui")

(defn ^{:stratum 0} handle-sync-prs [{:keys [state]}]
  (let [{:keys [prs error]} (persistence-pr/load-pr-items (when state {:state state}))
        cache (pr-cache/read-cache)
        prs-with-cache (pr-cache/apply-cached-policy (or prs []) cache)
        cached-risk (pr-cache/apply-cached-agent-risk (or prs []) cache)]
    (msg/prs-synced-with-cache prs-with-cache cached-risk error)))

(defn ^{:stratum 0} handle-discover-repos [{:keys [owner]}]
  (msg/repos-discovered (persistence-pr/discover-repos owner)))

(defn ^{:stratum 0} handle-browse-repos [{:keys [owner provider limit source]}]
  (let [result (persistence-pr/browse-repos {:owner owner :provider provider :limit limit})]
    (msg/repos-browsed (assoc result :source source))))

(defn ^{:stratum 0} handle-open-url [{:keys [url]}]
  (when url
    (try (browse/browse-url url) (catch Exception _ nil)))
  nil)

(defn ^{:stratum 0} handle-evaluate-policy [{:keys [pr pr-id]}]
  (try
    (let [result (policy-pack/evaluate-external-pr
                  (persistence-pr/load-policy-packs) pr)]
      (msg/policy-evaluated pr-id result))
    (catch Exception e
      (msg/policy-evaluated pr-id
                            {:evaluation/passed? nil
                             :evaluation/error (.getMessage e)}))))

(defn ^{:stratum 0} handle-batch-evaluate-policy
  "Evaluate policy for multiple PRs in batch.
   Returns a single :msg/review-completed message with all results,
   reusing the existing review-completed handler to merge policy data."
  [{:keys [prs]}]
  (try
    (let [packs (persistence-pr/load-policy-packs)]
      (msg/review-completed
       (mapv (fn [pr]
               {:pr-id  [(:pr/repo pr) (:pr/number pr)]
                :result (try
                          (policy-pack/evaluate-external-pr packs pr)
                          (catch Exception e
                            {:evaluation/passed? nil
                             :evaluation/error (.getMessage e)}))})
             prs)))
    (catch Exception _
      (msg/review-completed []))))

(defn ^{:stratum 0} handle-create-train [train-mgr {:keys [name description]
                                                    :or {description ""}}]
  (try
    (let [train-id (pr-train/create-train
                    train-mgr name
                    (java.util.UUID/randomUUID) description)]
      (msg/train-created train-id name))
    (catch Exception e
      (msg/side-effect-error
       (response/error (.getMessage e) {:data {:type :create-train}})))))

(defn ^{:stratum 0} handle-add-to-train [train-mgr {:keys [train-id prs]}]
  (try
    (doseq [pr prs]
      (pr-train/add-pr train-mgr train-id
                       (:pr/repo pr) (:pr/number pr)
                       (get pr :pr/url "") (get pr :pr/branch "")
                       (get pr :pr/title "")))
    (msg/prs-added-to-train (pr-train/get-train train-mgr train-id)
                            (count prs))
    (catch Exception e
      (msg/side-effect-error
       (response/error (.getMessage e) {:data {:type :add-to-train}})))))

(defn ^{:stratum 0} handle-merge-next [train-mgr {:keys [train-id]}]
  (try
    (let [result (pr-train/merge-next train-mgr train-id)]
      (if result
        (msg/merge-started (:pr-number result) (:train result))
        (msg/side-effect-error
         (response/error "No PRs ready to merge" {:data {:type :merge-next}}))))
    (catch Exception e
      (msg/side-effect-error
       (response/error (.getMessage e) {:data {:type :merge-next}})))))

(defn ^{:stratum 0} handle-review-prs [{:keys [prs]}]
  (try
    (let [packs (persistence-pr/load-policy-packs)]
      (msg/review-completed
       (mapv (fn [pr]
               {:pr-id  [(:pr/repo pr) (:pr/number pr)]
                :result (try
                          (policy-pack/evaluate-external-pr packs pr)
                          (catch Exception e
                            {:evaluation/passed? nil
                             :evaluation/error (.getMessage e)}))})
             prs)))
    (catch Exception e
      (msg/side-effect-error
       (response/error (.getMessage e) {:data {:type :review-prs}})))))

(defn ^{:stratum 0} handle-remediate-prs [{:keys [prs]}]
  (let [fixable (count (filter #(seq (get-in % [:pr/policy :evaluation/violations])) prs))]
    (msg/remediation-completed 0 fixable "Remediation via pr-lifecycle not yet wired")))

(defonce ^{:stratum 0} ^:private decompose-llm-client (delay (llm/create-client)))

(defn ^{:stratum 0} handle-fetch-pr-diff
  "Fetch PR diff and detail from GitHub CLI."
  [{:keys [repo number]}]
  (try
    (let [n (long (if (string? number) (Long/parseLong number) number))
          {:keys [diff detail]} (github/fetch-pr-diff-and-detail repo n)]
      (if (and (nil? diff) (nil? detail))
        (msg/pr-diff-fetched [repo n] nil nil (tr/t :chat/pr-diff-fetch-failed))
        (msg/pr-diff-fetched [repo n] diff detail nil)))
    (catch Throwable e
      (msg/pr-diff-fetched [repo number] nil nil (.getMessage e)))))

(defn ^{:stratum 0} handle-cache-policy-result [{:keys [pr-id result prs]}]
  (pr-cache/persist-policy-result! pr-id result prs)
  nil)

(defn ^{:stratum 0} handle-cache-risk-triage [{:keys [risk-map prs]}]
  (pr-cache/persist-risk-triage! risk-map prs)
  nil)

(defn ^{:stratum 0} handle-archive-workflows [{:keys [workflow-ids]}]
  (let [result (persistence/archive-workflows! workflow-ids)]
    (msg/workflows-archived result)))

;; Lazy LLM client — initialized on first chat message
(def ^{:stratum 0} llm-client (delay (llm/create-client)))

(defn ^{:stratum 0} format-check-context [checks]
  (str/join ", " (map #(str (:name %) "=" (-> % (get :conclusion :unknown) name)) checks)))

(defn ^{:stratum 0} format-pr-summary-line
  "Format a PR as a one-line summary for prompt context."
  [pr]
  (str "- " (:pr/repo pr) "#" (:pr/number pr) " " (:pr/title pr)))

(def ^{:stratum 0} action-pattern
  "Regex to parse [ACTION: type | label | description] from LLM response."
  #"\[ACTION:\s*(\S+)\s*\|\s*([^|]+?)\s*\|\s*([^\]]+?)\s*\]")

(defn ^{:stratum 0} action-match->action
  "Convert a regex match from action-pattern into a ChatAction map."
  [[_ action-type label description]]
  {:action      (keyword action-type)
   :label       (str/trim label)
   :description (str/trim description)})

(defn ^{:stratum 0} chat-msg->llm-msg
  "Convert an internal chat message to the LLM API format."
  [m]
  {:role (name (:role m)) :content (:content m)})

;------------------------------------------------------------------------------ Fleet risk triage
(def ^{:stratum 0} ^:private risk-line-pattern
  "Regex for parsing a single RISK: line from fleet triage LLM response."
  #"RISK:\s*(\S+#\d+)\s*\|\s*(\w+)\s*\|\s*(.*)")

(defn ^{:stratum 0} fleet-triage-system-prompt
  "Load the fleet triage system prompt from templates."
  []
  (prompts/get-template :fleet-triage/system))

(defn ^{:stratum 0} handle-reload-workflow-detail
  "Reload workflow detail from the persisted event file on disk."
  [{:keys [workflow-id]}]
  (when-let [detail (persistence/load-workflow-detail workflow-id)]
    (msg/workflow-detail-loaded workflow-id detail)))

(defn ^{:stratum 0} stop-tui!
  "Stop the miniforge TUI. Restores terminal state.
   Safe to call multiple times."
  [app]
  (tui/stop! app))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} operator-principal
  "Identity stamped on interventions this TUI requests: the OS account
   driving the session."
  []
  (or (System/getProperty "user.name") fallback-operator-principal))

(defn ^{:stratum 1} handle-decompose-pr
  "Decompose a large PR into sub-PRs.
   Entire body is wrapped in try/catch — no exceptions leak."
  [{:keys [pr decompose-fn]}]
  (let [pr-id [(:pr/repo pr) (:pr/number pr)]]
    (try
      (let [{:keys [diff detail]} (github/fetch-pr-diff-and-detail
                                   (:pr/repo pr) (:pr/number pr))
            changed-files (mapv :path (:files detail []))]
        (cond
          ;; Both fetches failed
          (and (nil? diff) (nil? detail))
          (msg/decomposition-started pr-id
                                     {:sub-prs []
                                      :message (tr/t :chat/pr-diff-fetch-failed)})

          ;; Decomposer omitted from the effect map
          (nil? decompose-fn)
          (msg/decomposition-started pr-id
                                     {:sub-prs []
                                      :message "Missing :decompose-fn on :decompose-pr effect"})

          :else
          (let [llm-fn (fn [req] (llm/complete @decompose-llm-client req))
                result (decompose-fn pr (or diff "") changed-files llm-fn)]
            (if (:ok? result)
              (let [plan (get-in result [:data :plan])]
                (msg/decomposition-started pr-id
                                           {:sub-prs (:sub-prs plan [])
                                            :strategy (:strategy plan)
                                            :original-size (:original-size plan)
                                            :coverage (:coverage plan)}))
              (msg/decomposition-started pr-id
                                         {:sub-prs []
                                          :message (or (get-in result [:error :message])
                                                       (tr/t :chat/decomposition-failed))})))))
      (catch Throwable e
        (msg/decomposition-started pr-id
                                   {:sub-prs []
                                    :message (.getMessage e)})))))

(defn ^{:stratum 1} build-pr-context-str
  "Build a text summary of PR data for the LLM system prompt."
  [{:keys [pr/behind-main? pr/branch pr/ci-status pr/number
           pr/policy pr/readiness pr/repo pr/risk pr/status pr/title
           pr/additions pr/deletions pr/changed-files-count pr/author]
    :or   {ci-status :unknown status :unknown}
    :as   pr}]
  (when pr
    (let [checks                                     (get pr :pr/ci-checks [])
          {:keys [readiness/score readiness/ready?]}  readiness
          {:keys [evaluation/passed?
                  evaluation/packs-applied]}          policy
          risk-level                                  (get risk :risk/level :unknown)
          risk-score                                  (:risk/score risk)
          risk-factors                                (:risk/factors risk)
          ci-str                                      (if (seq checks)
                                                        (tr/t :chat/pr-context-ci-checks {:checks (format-check-context checks)})
                                                        (tr/t :chat/pr-context-ci-status {:status (name ci-status)}))
          total-lines                                 (+ (or additions 0) (or deletions 0))
          provider                                    (if (and repo (str/starts-with? (str repo) "gitlab:"))
                                                        "GitLab" "GitHub")]
      (str (tr/t :chat/pr-context-header {:repo repo :number number :title title}) "\n"
           (tr/t :chat/pr-context-provider {:provider provider}) "\n"
           (tr/t :chat/pr-context-branch {:branch branch}) "\n"
           (tr/t :chat/pr-context-author {:author (or author "unknown")}) "\n"
           (tr/t :chat/pr-context-status {:status (name status)}) "\n"
           ci-str "\n"
           (tr/t :chat/pr-context-behind-main
                 {:state (tr/t (if behind-main? :chat/pr-context-yes :chat/pr-context-no))}) "\n"
           (when (pos? total-lines)
             (str (tr/t :chat/pr-context-change-size
                        {:additions additions :deletions deletions :total total-lines})
                  (when (pos? (or changed-files-count 0))
                    (tr/t :chat/pr-context-files {:files changed-files-count}))
                  "\n"))
           (when readiness
             (str (tr/t :chat/pr-context-readiness {:score score})
                  (when ready? (tr/t :chat/pr-context-ready))
                  "\n"))
           (when risk
             (str (tr/t :chat/pr-context-risk-level {:level (name risk-level)})
                  (when risk-score
                    (tr/t :chat/pr-context-risk-score {:score (format "%.2f" (double risk-score))}))
                  "\n"))
           (when (seq risk-factors)
             (str (tr/t :chat/pr-context-risk-factors) "\n"
                  (str/join "\n"
                            (map #(tr/t :chat/pr-context-risk-factor {:explanation (:explanation %)}) risk-factors))
                  "\n"))
           (when policy
             (str (tr/t :chat/pr-context-policy
                        {:status (tr/t (if passed? :chat/pr-context-policy-passed :chat/pr-context-policy-failed))})
                  (when-let [packs packs-applied]
                    (tr/t :chat/pr-context-packs {:packs (str/join ", " packs)}))
                  "\n"))))))

(defn ^{:stratum 1} parse-actions
  "Extract structured actions from LLM response text.
   Returns [clean-content actions-vec]."
  [content]
  (let [matches (re-seq action-pattern content)
        actions (mapv action-match->action matches)
        clean (-> content
                  (str/replace action-pattern "")
                  str/trim)]
    [clean actions]))

(defn ^{:stratum 1} parse-risk-line
  "Parse a single RISK: line into {:id [repo num] :level str :reason str}, or nil."
  [line]
  (when-let [[_ id-str level reason] (re-matches risk-line-pattern line)]
    (let [[repo num-str] (str/split id-str #"#" 2)
          num (coerce/safe-parse-int num-str)]
      (when num
        {:id     [repo num]
         :level  (str/lower-case (str/trim level))
         :reason (str/trim reason)}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} handle-control-action
  "Request a `:pause` / `:resume` / `:cancel` intervention on a workflow.

   Writes a `:supervisory/intervention-requested` event into the
   operator directory — the one governed control channel (Phase D
   decision 2). The runner's operator-event consumer picks it up,
   drives it through the intervention lifecycle, and flips the run's
   control state; the chips the TUI renders come back off the same
   stream. A write failure is surfaced as a flash message rather than
   swallowed: a control gesture that went nowhere must say so."
  [{:keys [action workflow-id]}]
  (try
    (let [result (es/request-intervention!
                  {:intervention/type action
                   :intervention/target-type :workflow
                   :intervention/target-id (str workflow-id)
                   :intervention/requested-by (operator-principal)
                   :intervention/request-source :tui})]
      (when (anomaly/anomaly? result)
        (msg/side-effect-error
         (response/error (:anomaly/message result)
                         {:data {:type :control-action}}))))
    (catch Exception e
      ;; Pass the exception itself, not (.getMessage e): response/error
      ;; preserves the class + a stack preview + any ex-data and fills a
      ;; blank/nil message (e.g. an NPE) instead of dropping to "Unknown
      ;; error".
      (msg/side-effect-error
       (response/error e {:data {:type :control-action}})))))

(defn ^{:stratum 2} handle-chat-execute-action
  "Execute a chat-suggested action. Routes to the appropriate handler
   based on the action type keyword."
  [{:keys [action context]}]
  (try
    (let [action-type (:action action)
          result (case action-type
                   :review
                   (if-let [pr (:pr context)]
                     (handle-review-prs {:prs [pr]})
                     (msg/chat-action-result {:success? false :message (tr/t :chat/no-pr-for-review)}))

                   :evaluate
                   (if-let [pr (:pr context)]
                     (handle-evaluate-policy {:pr pr :pr-id [(:pr/repo pr) (:pr/number pr)]})
                     (msg/chat-action-result {:success? false :message (tr/t :chat/no-pr-for-evaluation)}))

                   :sync
                   (handle-sync-prs {})

                   :open
                   (if-let [url (get-in context [:pr :pr/url])]
                     (do (handle-open-url {:url url})
                         (msg/chat-action-result {:success? true :message (tr/t :chat/opened-url {:url url})}))
                     (msg/chat-action-result {:success? false :message (tr/t :chat/no-pr-url)}))

                   :remediate
                   (if-let [pr (:pr context)]
                     (handle-remediate-prs {:prs [pr]})
                     (msg/chat-action-result {:success? false :message (tr/t :chat/no-pr-in-context)}))

                   :decompose
                   (if-let [pr (:pr context)]
                     (handle-decompose-pr (effect/decompose-pr pr))
                     (msg/chat-action-result {:success? false :message (tr/t :chat/no-pr-in-context)}))

                   (msg/chat-action-result
                    {:success? false
                     :message (tr/t :chat/unknown-action {:action (name (or action-type :none))})}))]
      (if (= :msg/side-effect-error (first result))
        (let [payload (second result)
              message (or (get-in payload [:error :message])
                          (:message payload)
                          (:error payload)
                          (tr/t :flash/action-failed))]
          (msg/chat-action-result {:success? false :message message}))
        result))
    (catch Exception e
      (msg/chat-action-result {:success? false :message (.getMessage e)}))))

(defn- ^{:stratum 2} build-context-section
  "Build the context section for the chat system prompt."
  [context]
  (case (get context :type :unknown)
    :pr-detail
    (prompts/render :chat/context-pr-detail
                    {:pr-context (build-pr-context-str (:pr context))})

    :pr-fleet
    (let [prs (:selected-prs context)
          n (count prs)]
      (prompts/render :chat/context-pr-fleet
                      {:total-prs     (get context :total-prs 0)
                       :active-filter (name (get context :active-filter :open))
                       :selected-summary
                       (if (pos? n)
                         (str n " PR(s) selected:\n"
                              (str/join "\n"
                                        (map format-pr-summary-line prs)))
                         "No PRs currently selected.")}))

    "Unknown context."))

(defn ^{:stratum 2} parse-risk-triage-response
  "Parse the full LLM triage response into a vector of assessments."
  [content]
  (into [] (keep parse-risk-line) (str/split-lines content)))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} build-chat-system-prompt
  "Build a context-aware system prompt for the chat LLM."
  [context]
  (prompts/render :chat/system
                  {:max-line-width (get context :max-line-width 60)
                   :context        (build-context-section context)}))

(defn ^{:stratum 3} handle-fleet-risk-triage
  "Send all PR summaries to LLM for fleet-level risk triage.
   Returns per-PR risk assessments."
  [{:keys [pr-summaries]}]
  (try
    (let [summaries-text (str/join "\n" (map :summary pr-summaries))
          ids (mapv :id pr-summaries)
          result (llm/complete @llm-client {:system (fleet-triage-system-prompt)
                                            :prompt summaries-text})]
      (if (llm/success? result)
        (let [content (llm/get-content result)
              assessments (parse-risk-triage-response content)
              matched (if (seq assessments)
                        assessments
                        (mapv #(hash-map :id % :level "medium" :reason "Unable to assess") ids))]
          (msg/fleet-risk-triaged matched))
        (msg/fleet-risk-triaged-error "LLM request failed")))
    (catch Exception e
      (msg/fleet-risk-triaged-error (.getMessage e)))))

;------------------------------------------------------------------------------ Layer 4

(defn ^{:stratum 4} handle-chat-send [{:keys [message context history]}]
  (try
    (let [system-prompt (build-chat-system-prompt context)
          messages (mapv chat-msg->llm-msg (or history []))
          request (cond-> {:system system-prompt}
                    (seq messages) (assoc :messages
                                          (conj messages
                                                {:role "user" :content message}))
                    (empty? messages) (assoc :prompt message))
          result (llm/complete @llm-client request)]
      (if (llm/success? result)
        (let [raw-content (llm/get-content result)
              [clean-content actions] (parse-actions raw-content)]
          (msg/chat-response clean-content actions))
        (msg/chat-response
         (tr/t :chat/llm-error
               {:error (get-in (llm/get-error result) [:message] (tr/t :chat/unknown-error))})
         [])))
    (catch Exception e
      (msg/chat-response (tr/t :chat/error {:error (.getMessage e)}) []))))

;------------------------------------------------------------------------------ Layer 5

;; Effect dispatcher
(defn ^{:stratum 5} dispatch-effect
  "Route a side-effect to its handler. Returns [msg-type payload] or nil."
  [train-mgr effect]
  (case (:type effect)
    :sync-prs          (handle-sync-prs effect)
    :discover-repos    (handle-discover-repos effect)
    :browse-repos      (handle-browse-repos effect)
    :open-url          (handle-open-url effect)
    :evaluate-policy   (handle-evaluate-policy effect)
    :batch-evaluate-policy (handle-batch-evaluate-policy effect)
    :create-train      (handle-create-train train-mgr effect)
    :add-to-train      (handle-add-to-train train-mgr effect)
    :merge-next        (handle-merge-next train-mgr effect)
    :review-prs        (handle-review-prs effect)
    :remediate-prs     (handle-remediate-prs effect)
    :cache-policy-result (handle-cache-policy-result effect)
    :cache-risk-triage   (handle-cache-risk-triage effect)
    :decompose-pr      (handle-decompose-pr effect)
    :fetch-pr-diff     (handle-fetch-pr-diff effect)
    :control-action    (handle-control-action effect)
    :archive-workflows (handle-archive-workflows effect)
    :chat-send         (handle-chat-send effect)
    :chat-execute-action (handle-chat-execute-action effect)
    :fleet-risk-triage (handle-fleet-risk-triage effect)
    :reload-workflow-detail (handle-reload-workflow-detail effect)
    nil))

;------------------------------------------------------------------------------ Layer 6

;; TUI lifecycle
(defn ^{:stratum 6} start-tui!
  "Start the miniforge TUI.

   Arguments:
   - event-stream - Event stream atom from event-stream/create-event-stream
   - opts         - {:throttle-ms 1000, :screen screen} optional overrides

   Returns: app atom. Call stop-tui! to shut down.

   The TUI will:
   1. Enter alternate screen mode
   2. Subscribe to the event stream
   3. Start the input polling loop
   4. Render the workflow list view

   The TUI blocks the calling thread until the user quits (q key)."
  [event-stream & [{:keys [throttle-ms screen load-limit]
                    :or {throttle-ms 1000 load-limit 100}}]]
  (let [;; Bind the train manager to the caller's stream (with the
        ;; supervisory materialized view attached, idempotently) so
        ;; train mutations publish governed events instead of nothing.
        _ (when event-stream (supervisory/ensure-attached! event-stream))
        train-mgr (if event-stream
                    (pr-train/create-manager {:event-stream event-stream})
                    (pr-train/create-manager))
        app (tui/create-app
             {:init   (fn []
                        (persistence-pr/load-all-into-model
                         (model/init-model)
                         {:limit load-limit}))
              :update update/update-model
              :view   view/root-view
              :screen screen
              :effect-handler (partial dispatch-effect train-mgr)
              :subscriptions
              (when event-stream
                (fn [dispatch-fn]
                  (subscription/subscribe-to-stream!
                   event-stream dispatch-fn
                   {:throttle-ms throttle-ms})))})]
    (tui/start! app)
    ;; Install SIGINT handler so Ctrl+C triggers graceful quit
    (let [quit-fn #(dosync (alter (:model-ref @app) assoc :quit? true))]
      (try
        (.addShutdownHook (Runtime/getRuntime)
                          (Thread. ^Runnable quit-fn))
        (catch Exception _)))
    ;; Block until quit
    (try
      (while (not (:quit? (tui/get-model app)))
        (Thread/sleep 50))
      (finally
        (tui/stop! app)))
    app))

(defn ^{:stratum 6} start-standalone-tui!
  "Start the TUI in standalone monitoring mode.
   Discovers and tail-follows workflow event files from ~/.miniforge/events/.
   Does not require an in-memory event stream.

   opts:
   - :debug - when true, sets log level to :debug before starting"
  [& [opts]]
  (when (:debug opts)
    (tui/set-log-level! :debug))
  (let [;; Standalone mode has no caller stream: create a governed one
        ;; (default file sink → ~/.miniforge/events) with supervisory
        ;; attached, so TUI-driven train merges become durable events
        ;; the operator console ingests.
        train-stream (doto (es/create-event-stream)
                       (supervisory/ensure-attached!))
        train-mgr (pr-train/create-manager {:event-stream train-stream})
        app (tui/create-app
             {:init   (fn []
                        (-> (model/init-model)
                            (persistence/load-workflows-into-model {:limit (:load-limit opts 100)})
                            (persistence-pr/load-all-into-model    {:limit (:load-limit opts 100)})))
              :update update/update-model
              :view   view/root-view
              :screen (:screen opts)
              :effect-handler (partial dispatch-effect train-mgr)
              :subscriptions
              (fn [dispatch-fn]
                (file-subscription/subscribe-to-files!
                 dispatch-fn
                 {:poll-ms (:poll-ms opts 500)
                  :scan-ms (:scan-ms opts 2000)
                  :hydrate-existing? false}))})]
    (tui/start! app)
    ;; Install SIGINT handler so Ctrl+C triggers graceful quit
    (let [quit-fn #(dosync (alter (:model-ref @app) assoc :quit? true))]
      (try
        (.addShutdownHook (Runtime/getRuntime)
                          (Thread. ^Runnable quit-fn))
        (catch Exception _)))
    (try
      (while (not (:quit? (tui/get-model app)))
        (Thread/sleep 50))
      (finally
        (tui/stop! app)))
    app))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Start TUI with event stream
  (def stream (es/create-event-stream))
  (def app (future (start-tui! stream)))

  ;; Send test events
  (es/publish! stream (es/workflow-started stream (random-uuid) {:name "test-wf"}))

  ;; Stop
  (stop-tui! @app)

  :leave-this-here)
