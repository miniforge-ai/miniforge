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
   [ai.miniforge.web-dashboard.messages :as msg]
   [ai.miniforge.web-dashboard.views.workflows.parts
    :refer [dependency-summary event-message event-metric-items format-time workflow-card
            workflow-dependency-section workflow-empty-state workflow-metric-fields
            workflow-panel-controls]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} workflow-events-fragment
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

(defn ^{:stratum 0} workflow-list-fragment
  "Workflow list fragment — expandable cards."
  [workflows]
  (html
   (if (empty? workflows)
     (workflow-empty-state)
     [:div.workflow-card-list (map workflow-card workflows)])))

(defn- ^{:stratum 0} workflow-panel-meta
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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} workflow-detail-panel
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
(defn ^{:stratum 1} workflows-view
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

;------------------------------------------------------------------------------ Layer 2

;; Workflow detail view (direct URL fallback)
(defn ^{:stratum 2} workflow-detail-view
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
