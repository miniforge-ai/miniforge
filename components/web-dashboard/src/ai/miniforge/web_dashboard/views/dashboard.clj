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
(ns ai.miniforge.web-dashboard.views.dashboard
  "Dashboard view components with high information density."
  (:require
   [hiccup2.core :refer [html]]
   [ai.miniforge.web-dashboard.components :as c]
   [ai.miniforge.web-dashboard.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

;; Dashboard fragments
(defn ^{:stratum 0} stats-fragment
  "Stats cards fragment for htmx updates. Current counts only: no earlier
   snapshot is kept, so there is no trend to show (ui-restraint UI-002)."
  [stats]
  (html
   [:div.stats-grid
    (c/stat-card (str (get-in stats [:workflows :running] 0))
                 (msg/t :dash/stat-running-workflows)
                 {:href "/workflows"})
    (c/stat-card (str (get-in stats [:workflows :total] 0))
                 (msg/t :dash/stat-total-workflows)
                 {:href "/workflows"})
    (c/stat-card (str (get-in stats [:trains :active]))
                 (msg/t :dash/stat-active-trains)
                 {:href "/fleet"})
    (c/stat-card (str (get-in stats [:health :critical]))
                 (msg/t :dash/stat-critical-risks)
                 {:href "/dag"})]))

(defn ^{:stratum 0} risk-analysis-fragment
  "Risk analysis fragment for htmx updates."
  [risk-data]
  (html
   [:div.risk-panel
    [:h3.section-title (msg/t :dash/risk-analysis-title)]
    [:div.risk-summary
     [:div.risk-badge.risk-high (msg/t :dash/risk-high {:count (get-in risk-data [:summary :high])})]
     [:div.risk-badge.risk-medium (msg/t :dash/risk-medium {:count (get-in risk-data [:summary :medium])})]
     [:div.risk-badge.risk-low (msg/t :dash/risk-low {:count (get-in risk-data [:summary :low])})]]
    [:div.risk-list
     (for [risk (take 5 (:risks risk-data))]
       [:div.risk-item {:class (str "risk-" (name (:risk-level risk)))}
        [:div.risk-header
         [:span.risk-score (:risk-score risk)]
         [:span.risk-name (:train-name risk)]]
        [:div.risk-factors
         (for [factor (:factors risk)]
           [:span.risk-factor {:class (str "severity-" (name (:severity factor)))}
            (msg/t :dash/risk-factor
                   {:type (name (:type factor)) :count (:count factor)})])]])]]))

(defn ^{:stratum 0} activity-fragment
  "Recent activity fragment for htmx updates."
  [activities]
  (html
   [:div.activity-feed
    [:h3.section-title (msg/t :dash/recent-activity-title)]
    [:div.activity-list
     (for [activity (take 10 activities)]
       [:div.activity-item
        [:span.activity-time
         (if (:timestamp activity)
           ;; date-format pattern is a machine spec, not translatable prose
           (str (.format (java.text.SimpleDateFormat. "HH:mm:ss")
                         (:timestamp activity)))
           (msg/t :time/none))]
        [:span.activity-message (:message activity)]
        [:a.activity-link {:href (str "/train/" (:train-id activity))} "→"]])]]))

(defn ^{:stratum 0} workflow-summary-fragment
  "Workflow summary fragment for dashboard."
  [workflows]
  (html
   [:div.workflow-summary
    [:h3.section-title (msg/t :dash/workflows-summary-title {:count (count workflows)})]
    (if (empty? workflows)
      [:div.empty-state [:p (msg/t :dash/no-workflows-running)]]
      [:div.workflow-summary-list
       (for [wf (take 5 workflows)]
         [:div.workflow-summary-item
          {:class (str "wf-status-" (name (get wf :status :unknown)))}
          [:div.wf-summary-header
           [:a.wf-summary-name {:href (str "/workflow/" (:id wf))}
            (get wf :name (msg/t :dash/unnamed-workflow))]
           [:span.wf-summary-badge
            {:class (str "badge-" (name (get wf :status :unknown)))}
            (name (get wf :status :unknown))]]
          [:div.wf-summary-detail
           [:span.wf-phase (msg/t :phase/label
                                  {:phase (get wf :phase (msg/t :time/none))})]
           [:div.wf-progress-bar
            [:div.wf-progress-fill
             {:style (str "width:" (get wf :progress 0) "%")}]]]])])]))

(defn ^{:stratum 0} fleet-grid-fragment
  "Fleet status grid fragment for htmx updates."
  [fleet-state]
  (html
   [:div.fleet-grid
    [:h3.section-title (msg/t :dash/fleet-status-title {:count (count (:trains fleet-state))})]
    [:div.repo-groups
     (for [[repo prs] (take 10 (:repos fleet-state))]
       [:div.repo-group
        [:div.repo-name repo]
        [:div.pr-count (msg/t :pr/count {:count (count prs)})]])]]))

;------------------------------------------------------------------------------ Layer 1

;; Main dashboard view
(defn ^{:stratum 1} dashboard-view
  "Main dashboard view with high information density."
  [layout state]
  (layout :dashboard (msg/t :layout/nav-dashboard)
          [:div.dashboard-grid
    ;; Stats section
           [:section#stats-section.section
            {:hx-get "/api/stats"
             :hx-trigger "refresh from:body, every 10s"
             :hx-swap "innerHTML"
             :data-filter-refresh "true"}
            (stats-fragment (:stats state))]

    ;; Workflow summary
           [:section#workflows-summary-section.section
            {:hx-get "/api/dashboard/workflows"
             :hx-trigger "refresh from:body, every 10s"
             :hx-swap "innerHTML"
             :data-filter-refresh "true"}
            (workflow-summary-fragment (:workflows state))]

    ;; Risk analysis section
           [:section#risk-section.section
            {:hx-get "/api/risk"
             :hx-trigger "refresh from:body, every 30s"
             :hx-swap "innerHTML"
             :data-filter-refresh "true"}
            (risk-analysis-fragment (:risk state))]

    ;; Fleet overview
           [:section#fleet-section.section
            {:hx-get "/api/fleet/grid"
             :hx-trigger "refresh from:body, every 15s"
             :hx-swap "innerHTML"
             :data-filter-refresh "true"}
            (fleet-grid-fragment (:fleet state))]

    ;; Recent activity
           [:section#activity-section.section
            {:hx-get "/api/activity"
             :hx-trigger "refresh from:body, every 10s"
             :hx-swap "innerHTML"
             :data-filter-refresh "true"}
            (activity-fragment (:activity state))]]))
