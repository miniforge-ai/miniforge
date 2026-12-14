;; Copyright 2025 miniforge.ai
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
(ns ai.miniforge.web-dashboard.views.workflows
  "Workflow list and detail views."
  (:require
   [clojure.string :as str]
   [hiccup2.core :refer [html]]
   [ai.miniforge.web-dashboard.components :as c]
   [ai.miniforge.web-dashboard.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

;; Duration thresholds — not locale-dependent (math, not translation)
(def ^{:stratum 0} ^:private ms-per-second 1000)

(def ^{:stratum 0} ^:private ms-per-minute 60000)

;; Workflow fragments
(defn ^{:stratum 0} format-time
  [ts]
  (let [date (cond
               (instance? java.util.Date ts) ts
               (instance? java.time.Instant ts) (java.util.Date/from ts)
               (string? ts) (try
                              (java.util.Date/from (java.time.Instant/parse ts))
                              (catch Exception _ nil))
               :else nil)]
    (if date
      ;; date-format pattern is a machine spec, not translatable prose
      (.format (java.text.SimpleDateFormat. "HH:mm:ss") date)
      (msg/t :time/none))))

(defn ^{:stratum 0} format-cost
  [cost-usd]
  (when (number? cost-usd)
    (format "$%.4f" (double cost-usd))))

(defn- ^{:stratum 0} humanize-keyword
  [kw]
  (-> (name kw)
      (str/replace "-" " ")
      (str/replace "_" " ")))

(defn ^{:stratum 0} dependency-kind-label
  [dependency]
  (msg/t (keyword "workflow.dependency-kind" (name (or (:dependency/kind dependency)
                                                       :environment)))))

(defn ^{:stratum 0} dependency-status-label
  [dependency]
  (msg/t (keyword "workflow.dependency-status" (name (or (:dependency/status dependency)
                                                         :healthy)))))

(defn ^{:stratum 0} dependency-badge-variant
  [dependency]
  (case (:dependency/status dependency)
    (:operator-action-required :misconfigured :unavailable) :error
    :degraded :warning
    :success))

(defn ^{:stratum 0} event-message
  "Return the best human-readable message string for an event, or nil.

  The event schema uses different fields depending on event type:
  - :agent/chunk events carry streaming text in :chunk/delta (not :event/message).
    We trim whitespace and return nil for blank deltas so the UI skips empty chunks.
  - All other events use :event/message (canonical field) or the legacy :message
    key that predates the namespaced schema — both are checked to handle old events
    already persisted to disk.
  - :workflow/failed events additionally carry a :workflow/failure-reason that has
    no corresponding :event/message entry; we surface it with a translated prefix."
  [evt]
  (if (= :agent/chunk (:event/type evt))
    ;; Streaming chunks: text lives in :chunk/delta, not :event/message
    (some-> (:chunk/delta evt) str/trim not-empty)
    (or (:message evt)                          ; legacy un-namespaced key (older persisted events)
        (:event/message evt)                    ; canonical namespaced key
        (when-let [reason (:workflow/failure-reason evt)]
          ;; failure events don't set :event/message — surface reason with i18n prefix
          (str (msg/t :metric/failure-prefix) reason)))))

(defn- ^{:stratum 0} coalesce-metric
  "Return the first non-nil metric value across phase and workflow namespaces."
  [evt phase-key wf-key]
  (or (get evt phase-key) (get evt wf-key)))

(defn ^{:stratum 0} status-label
  "Human-readable status label."
  [status]
  (msg/t (keyword "workflow.status" (name (or status :unknown)))))

(defn- ^{:stratum 0} workflow-empty-state
  "Empty-state placeholder shown when there are no workflow runs."
  []
  [:div.empty-state
   [:h3 (msg/t :workflow/none-heading)]
   [:p (msg/t :workflow/none-body)]
   [:code.empty-code "miniforge workflow run examples/workflows/simple.edn"]
   [:p.empty-hint (msg/t :workflow/none-hint)]])

(defn- ^{:stratum 0} workflow-panel-controls
  "Pause/resume/cancel buttons — only rendered for running workflows.
   Each posts the matching intervention verb; `cancel` is the operation
   the pre-D-4 command channel called `stop`."
  [workflow-id]
  [:div.workflow-panel-controls
   [:button.btn.btn-sm
    {:data-action "workflow-command"
     :data-workflow-id workflow-id
     :data-command "pause"
     :title (msg/t :cp/btn-pause)}
    (msg/t :cp/btn-pause)]
   [:button.btn.btn-sm
    {:data-action "workflow-command"
     :data-workflow-id workflow-id
     :data-command "resume"
     :title (msg/t :cp/btn-resume)}
    (msg/t :cp/btn-resume)]
   [:button.btn.btn-sm.btn-danger
    {:data-action "workflow-command"
     :data-workflow-id workflow-id
     :data-command "cancel"
     :data-confirm (msg/t :workflow/cancel-confirm)
     :title (msg/t :workflow/btn-cancel)}
    (msg/t :workflow/btn-cancel)]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} format-duration-ms
  [duration-ms]
  (when (number? duration-ms)
    (cond
      (< duration-ms ms-per-second) (str duration-ms (msg/t :duration/ms-suffix))
      (< duration-ms ms-per-minute) (format "%.1f%s" (/ duration-ms (double ms-per-second))
                                            (msg/t :duration/s-suffix))
      :else                         (format "%.1f%s" (/ duration-ms (double ms-per-minute))
                                            (msg/t :duration/min-suffix)))))

(defn ^{:stratum 1} dependency-display-name
  [dependency]
  (let [dependency-id (:dependency/id dependency)
        vendor (:dependency/vendor dependency)]
    (cond
      vendor (str/capitalize (humanize-keyword vendor))
      (keyword? dependency-id) (str/capitalize (humanize-keyword dependency-id))
      (string? dependency-id) dependency-id
      dependency-id (str dependency-id)
      :else (msg/t :time/none))))

(defn ^{:stratum 1} dependency-detail-items
  [dependency]
  (cond-> [(dependency-kind-label dependency)]
    (:dependency/class dependency)
    (conj (humanize-keyword (:dependency/class dependency)))

    (:dependency/retryability dependency)
    (conj (humanize-keyword (:dependency/retryability dependency)))))

(defn- ^{:stratum 1} workflow-card-summary
  "The [:summary ...] element for a single workflow card."
  [wf status]
  [:summary.workflow-card-summary
   [:span.wf-status-dot (c/status-dot status)]
   [:span.wf-name (:name wf)]
   [:span.wf-badge {:class (str "badge-" (name status))}
    (status-label status)]
   (when-let [dependency-issues (seq (:dependency-issues wf))]
     (c/badge (msg/t :workflow/dependency-issue-count
                     {:count (count dependency-issues)})
              {:variant (let [severity (get wf :dependency-severity)]
                          (if (keyword? severity) severity :warning))}))
   [:span.wf-phase (or (some-> (:phase wf) name) (msg/t :time/none))]
   [:div.wf-progress-inline
    [:div.wf-progress-track
     [:div.wf-progress-fill
      {:style (str "width:" (get wf :progress 0) "%")}]]]
   [:span.wf-time (format-time (:started-at wf))]
   [:span.wf-expand-icon "▸"]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} dependency-summary
  [dependency]
  (msg/t :workflow/dependency-summary
         {:dependency (dependency-display-name dependency)
          :status (dependency-status-label dependency)}))

(defn ^{:stratum 2} event-metric-items
  "Render compact per-event metrics as a seq of display strings."
  [evt]
  (let [duration-ms (coalesce-metric evt :phase/duration-ms :workflow/duration-ms)
        tokens      (coalesce-metric evt :phase/tokens      :workflow/tokens)
        cost-usd    (coalesce-metric evt :phase/cost-usd    :workflow/cost-usd)]
    (cond-> []
      (:phase/outcome evt) (conj (str (msg/t :metric/outcome-prefix) (name (:phase/outcome evt))))
      duration-ms          (conj (format-duration-ms duration-ms))
      tokens               (conj (str tokens (msg/t :metric/tokens-suffix)))
      cost-usd             (conj (format-cost cost-usd)))))

(defn- ^{:stratum 2} workflow-card
  "One full [:details ...] card for a single workflow."
  [wf]
  (let [wf-id  (str (:id wf))
        status (get wf :status :unknown)]
    [:details.workflow-card
     {:id                  wf-id
      :data-workflow-id    wf-id
      :data-refresh-holder ""
      :hx-get              (str "/api/workflow/" wf-id "/panel")
      :hx-trigger          "toggle once"
      :hx-target           (str "#wf-panel-" wf-id)
      :hx-swap             "innerHTML"}
     (workflow-card-summary wf status)
     [:div.workflow-card-body
      {:id               (str "wf-panel-" wf-id)
       :data-workflow-id wf-id}]]))

(defn- ^{:stratum 2} workflow-metric-fields
  "Return a seq of [css-class label-text] tuples for non-nil metric fields.
   Used by workflow-panel-meta to render each metric span generically."
  [workflow]
  (cond-> []
    (get-in workflow [:metrics :tokens])
    (conj [:workflow-tokens (msg/t :workflow/metric-tokens
                                   {:value (str (get-in workflow [:metrics :tokens]))})])

    (format-duration-ms (get-in workflow [:metrics :duration-ms]))
    (conj [:workflow-duration (msg/t :workflow/metric-duration
                                     {:value (format-duration-ms (get-in workflow [:metrics :duration-ms]))})])

    (format-cost (get-in workflow [:metrics :cost-usd]))
    (conj [:workflow-cost (msg/t :workflow/metric-cost
                                 {:value (format-cost (get-in workflow [:metrics :cost-usd]))})])

    (:started-at workflow)
    (conj [:workflow-started (msg/t :workflow/metric-started
                                    {:value (format-time (:started-at workflow))})])))

(defn- ^{:stratum 2} workflow-dependency-section
  [workflow]
  (let [dependency-issues (:dependency-issues workflow)]
    [:div.workflow-panel-dependencies
     [:h4.section-title (msg/t :workflow/dependency-section)]
     (if (seq dependency-issues)
       [:div.workflow-dependency-list
        (for [dependency dependency-issues]
          [:div.workflow-dependency-item
           [:div.workflow-dependency-header
            (c/badge (dependency-status-label dependency)
                     {:variant (dependency-badge-variant dependency)})
            [:span.workflow-dependency-name (dependency-display-name dependency)]]
           [:div.workflow-dependency-details
            (str/join " • " (dependency-detail-items dependency))]
           (when-let [message (:dependency/message dependency)]
             [:div.workflow-dependency-message message])])]
       [:div.workflow-dependency-empty (msg/t :workflow/dependency-none)])]))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} workflow-events-fragment
  "Event list fragment for htmx updates."
  [events]
  (html
   (if (empty? events)
     [:div.empty-state [:p (msg/t :workflow/no-events)]]
     [:div.event-list
      (for [evt (take 200 events)]
        (let [evt-type    (get evt :event/type "unknown")
              evt-ts      (:event/timestamp evt)
              evt-phase   (or (:workflow/phase evt) (:phase evt))
              type-name   (if (keyword? evt-type) (name evt-type) (str evt-type))
              metric-items (event-metric-items evt)]
          [:div.event-item {:class (str "event-" (str/replace type-name #"/" "-"))}
           [:span.event-time (format-time evt-ts)]
           [:span.event-type type-name]
           (when evt-phase
             [:span.event-phase (str evt-phase)])
           (when-let [msg (event-message evt)]
             [:span.event-message msg])
           (when (seq metric-items)
             [:span.event-metrics (str/join " • " metric-items)])]))])))

(defn ^{:stratum 3} workflow-list-fragment
  "Workflow list fragment — expandable cards."
  [workflows]
  (html
   (if (empty? workflows)
     (workflow-empty-state)
     [:div.workflow-card-list (map workflow-card workflows)])))

(defn- ^{:stratum 3} workflow-panel-meta
  "Meta row: status badge, phase, progress, and any available metric fields."
  [workflow]
  [:div.workflow-panel-meta
   [:span (c/badge (name (get workflow :status :unknown))
                   {:variant (case (:status workflow)
                               :completed :success
                               :running   :info
                               :failed    :error
                               :stale     :warning
                               :neutral)})]
   [:span.workflow-phase    (msg/t :phase/label
                                   {:phase (get workflow :phase (msg/t :time/none))})]
   [:span.workflow-progress (msg/t :workflow/panel-progress
                                   {:progress (get workflow :progress 0)})]
   (when-let [failure-attribution (:failure-attribution workflow)]
     [:span.workflow-dependency-attribution
      (dependency-summary failure-attribution)])
   (for [[css-class label-text] (workflow-metric-fields workflow)]
     [:span {:class (name css-class)} label-text])])

;------------------------------------------------------------------------------ Layer 4

(defn ^{:stratum 4} workflow-detail-panel
  "Inline detail panel loaded on card expand."
  [workflow events]
  (html
   [:div.workflow-panel
    {:data-workflow-id (str (:id workflow))}
    (workflow-panel-meta workflow)
    (workflow-dependency-section workflow)

    ;; Streaming output — always rendered so JS can update it in real-time
    [:div.workflow-panel-output
     [:h4.section-title (msg/t :workflow/section-latest-output)]
     [:pre.workflow-stream-preview
      {:id (str "wf-streaming-" (:id workflow))}
      (get workflow :latest-output "")]]

    ;; Controls — only for running workflows
    (when (= :running (:status workflow))
      (workflow-panel-controls (:id workflow)))

    ;; Event timeline
    [:div.workflow-panel-events
     [:h4.section-title (msg/t :workflow/section-event-timeline)]
     [:div {:id               (str "wf-events-" (:id workflow))
            :data-workflow-id (str (:id workflow))
            :hx-get           (str "/api/workflow/" (:id workflow) "/events")
            :hx-trigger       "refresh from:body, every 5s"
            :hx-swap          "innerHTML"}
      (workflow-events-fragment events)]]]))

;; Page views
(defn ^{:stratum 4} workflows-view
  "Workflows list page view."
  [layout workflows]
  (layout :workflows (msg/t :layout/nav-workflows)
   [:div.workflows-page
    [:section.workflows-section
     [:div.workflows-header.aggregate-header
      [:div.workflows-title-group
       [:h2 (msg/t :workflow/runs-heading)]
       [:p.subtitle (msg/t :workflow/runs-subtitle)]
       [:span.workflows-count
        (msg/t (if (= 1 (count workflows))
                 :workflow/count-one
                 :workflow/count-many)
               {:count (count workflows)})]]
      [:div.pane-filter-toolbar
       [:div#filter-chips.filter-chips]
       [:div.filter-actions
        [:button.btn.btn-sm.btn-ghost.filter-add
         {:hx-get "/api/filter-fields?scope=local&pane=workflows"
          :hx-target "#filter-modal-container"
          :hx-swap "innerHTML"
          :title (msg/t :filter/add-pane-title)}
         (msg/t :action/filter)]]]]
     ;; Refresh on WebSocket push. app.js skips the refresh while one of this
     ;; panel's cards is open, so the swap does not close it.
     [:div#workflows-content
      {:hx-get            "/api/workflows"
       :hx-trigger        "refresh from:body"
       :hx-swap           "innerHTML"
       :data-hold-refresh ""}
      (workflow-list-fragment workflows)]]

    ;; Archived section — loads in background, static data
    [:section.archived-section
     [:div.archived-header
      [:h3 (msg/t :workflow/archived-heading)]
      [:button.btn.btn-sm.btn-ghost
       {:hx-post "/api/archive/retention"
        :hx-vals "{\"max_age_days\": 30}"
        :hx-confirm (msg/t :workflow/archived-confirm)
        :hx-target "#archived-content"
        :hx-swap "innerHTML"}
       (msg/t :workflow/archived-cleanup)]]
     [:div#archived-content
      {:hx-get "/api/archived-workflows"
       :hx-trigger "load"
       :hx-swap "innerHTML"}
      [:div.loading-spinner (msg/t :archived/scanning)]]]]))

;------------------------------------------------------------------------------ Layer 5

;; Workflow detail view (direct URL fallback)
(defn ^{:stratum 5} workflow-detail-view
  "Detailed workflow view for direct URL access. Redirects to workflows page."
  [layout workflow events]
  (if (:error workflow)
    (layout :workflows (msg/t :status/error) [:div.error (:error workflow)])
    (layout :workflows (msg/t :workflow/detail-title {:name (:name workflow)})
     [:div.workflow-detail
      [:div.workflow-header
       [:a.back-link {:href "/workflows"} (msg/t :workflow/back-link)]
       [:h2 (:name workflow)]]
      [:div#workflow-detail-panel
       {:data-workflow-id (str (:id workflow))}
       (workflow-detail-panel workflow events)]])))
