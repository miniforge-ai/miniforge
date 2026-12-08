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
(ns ai.miniforge.web-dashboard.views
  "Production-ready server-side rendered views for web dashboard.

   Tableau-inspired dense visualization with terminal aesthetic.
   No build step required - pure server-side rendering."
  (:require
   [cheshire.core :as json]
   [clojure.string :as str]
   [hiccup.page :as page]
   [hiccup.util :as hutil]
   [ai.miniforge.web-dashboard.messages :as messages]
   [ai.miniforge.web-dashboard.views.dashboard :as dashboard]
   [ai.miniforge.web-dashboard.views.fleet :as fleet]
   [ai.miniforge.web-dashboard.views.dag :as dag]
   [ai.miniforge.web-dashboard.views.evidence :as evidence]
   [ai.miniforge.web-dashboard.views.workflows :as workflows]
   [ai.miniforge.web-dashboard.views.archived :as archived]
   [ai.miniforge.web-dashboard.views.control-plane :as control-plane]))

;------------------------------------------------------------------------------ Layer 0

;; Layout and shared utilities
(def ^{:stratum 0} ^:private stylesheet-path
  "/css/app.css")

(def ^{:stratum 0} ^:private htmx-script-path
  "/js/htmx.min.js")

(def ^{:stratum 0} ^:private htmx-ws-script-path
  "/js/htmx-ws.js")

(def ^{:stratum 0} ^:private i18n-script-path
  "/js/i18n.js")

(def ^{:stratum 0} ^:private app-script-path
  "/js/app.js")

(def ^{:stratum 0} ^:private filter-script-paths
  ["/js/filters/runtime.js"
   "/js/filters/state.js"
   "/js/filters/persistence.js"
   "/js/filters/apply.js"
   "/js/filters/ui.js"
   "/js/filters/init.js"])

(defn- ^{:stratum 0} messages-hydration-script
  "Serialize the loaded message catalog into an inline <script> block so
   the browser-side translator has the same strings the server uses.

   Locale today is en-US only. When a second locale lands, this is the
   place to negotiate Accept-Language → catalog → emit."
  []
  (let [payload (json/generate-string (messages/all-as-json-map))
        ;; Standard JSON-in-HTML escape: prevent the JSON from terminating
        ;; the <script> early if a string value ever contains `</`.
        safe (str/replace payload "</" "<\\/")]
    [:script (hutil/raw-string (str "window.MINIFORGE_MESSAGES = " safe ";"))]))

(def ^{:stratum 0} ^:private sidebar-nav-items
  [{:pane :dashboard     :href "/"              :label-key :layout/nav-dashboard}
   {:pane :fleet         :href "/fleet"         :label-key :layout/nav-pr-fleet}
   {:pane :task-status   :href "/dag"           :label-key :layout/nav-task-status}
   {:pane :evidence      :href "/evidence"      :label-key :layout/nav-evidence}
   {:pane :workflows     :href "/workflows"     :label-key :layout/nav-workflows}
   {:pane :control-plane :href "/control-plane" :label-key :layout/nav-control-plane}])

(defn ^{:stratum 0} title->pane
  "Convert page title to pane keyword for filter context."
  [title]
  (case title
    "Task Status" :task-status
    "PR Fleet" :fleet
    "Evidence" :evidence
    "Workflows" :workflows
    "Dashboard" :dashboard
    :task-status))

(defn- ^{:stratum 0} event-item
  [{:keys [icon text]}]
  [:div.event-item
   [:span.event-icon icon]
   [:span.event-text text]])

(defn- ^{:stratum 0} banner-left
  []
  [:div.banner-left
   [:div.logo-container
    [:img.banner-logo {:src "/img/miniforge_logo.png"
                       :alt "Miniforge"}]
    [:div.logo-tagline (messages/t :layout/logo-tagline)]]])

(defn- ^{:stratum 0} share-button
  []
  [:button.btn.btn-sm.btn-ghost
   {:onclick "window.miniforge.filters && window.miniforge.filters.shareCurrentView()"
    :title (messages/t :layout/share-title)}
   (messages/t :layout/share-label)])

(def ^{:stratum 0} ^:private theme-options
  "Theme ids app.js accepts, in picker order, with their label keys. The
   first is the default: auto follows the OS color scheme."
  [["auto"          :layout/theme-auto]
   ["light"         :layout/theme-light]
   ["dark"          :layout/theme-dark]
   ["high-contrast" :layout/theme-high-contrast]])

(defn- ^{:stratum 0} refresh-button
  []
  [:button.btn.btn-sm.btn-ghost
   {:onclick "location.reload()"}
   (messages/t :layout/refresh-label)])

(defn- ^{:stratum 0} clear-filters-button
  []
  [:button.btn.btn-sm.btn-ghost
   {:onclick "window.miniforge.filters && window.miniforge.filters.clearFilters('global')"
    :title (messages/t :layout/clear-filters-title)}
   (messages/t :layout/clear-label)])

(defn- ^{:stratum 0} add-filter-button
  []
  [:button.btn.btn-sm.btn-ghost.filter-add
   {:hx-get "/api/filter-fields?scope=global"
    :hx-target "#filter-modal-container"
    :hx-swap "innerHTML"
    :title (messages/t :layout/add-filter-title)}
   (messages/t :action/filter)])

(defn- ^{:stratum 0} save-view-button
  []
  [:button.btn.btn-sm.btn-ghost
   {:onclick (messages/t :layout/save-view-onclick)
    :title (messages/t :layout/save-view-title)}
   (messages/t :layout/save-view-label)])

(defn- ^{:stratum 0} nav-item
  [current-pane {:keys [pane href label-key]}]
  (let [active-class (when (= current-pane pane) "active")
        label (messages/t label-key)]
    [:a.nav-item {:href href
                  :class active-class}
     [:span.icon "▸"] label]))

(defn- ^{:stratum 0} page-main
  [title body]
  [:main.main
   [:div.page-header
    [:h1.page-title title]]
   (into [:div.content] body)])

(defn- ^{:stratum 0} filter-modal-container
  []
  [:div#filter-modal-container])

;; Public API - Re-exports from subdirectories
;; Dashboard views
(def ^{:stratum 0} stats-fragment dashboard/stats-fragment)

(def ^{:stratum 0} risk-analysis-fragment dashboard/risk-analysis-fragment)

(def ^{:stratum 0} activity-fragment dashboard/activity-fragment)

(def ^{:stratum 0} fleet-grid-fragment dashboard/fleet-grid-fragment)

;; Fleet views
(def ^{:stratum 0} train-list-fragment fleet/train-list-fragment)

;; DAG views
(def ^{:stratum 0} filter-modal-fragment dag/filter-modal-fragment)

;; Evidence views
(def ^{:stratum 0} evidence-list-fragment evidence/evidence-list-fragment)

;; Workflow views
(def ^{:stratum 0} workflow-list-fragment workflows/workflow-list-fragment)

(def ^{:stratum 0} workflow-summary-fragment dashboard/workflow-summary-fragment)

(def ^{:stratum 0} workflow-events-fragment workflows/workflow-events-fragment)

(def ^{:stratum 0} workflow-detail-panel workflows/workflow-detail-panel)

(def ^{:stratum 0} archived-workflow-list-fragment archived/archived-workflow-list-fragment)

;; Control Plane views
(def ^{:stratum 0} agents-grid-fragment control-plane/agents-grid-fragment)

(def ^{:stratum 0} decision-queue-fragment control-plane/decision-queue-fragment)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} page-head
  [title]
  [:head
   [:meta {:charset "utf-8"}]
   [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
   [:title (messages/t :layout/page-title {:title title})]
   [:link {:rel "stylesheet" :href stylesheet-path}]
   (messages-hydration-script)
   [:script {:src i18n-script-path}]
   [:script {:src htmx-script-path}]
   [:script {:src htmx-ws-script-path}]])

(defn- ^{:stratum 1} event-banner
  []
  (let [event-items [{:icon "⚡" :text (messages/t :layout/event-build-passing)}
                     {:icon "✓" :text (messages/t :layout/event-prs-merged)}]]
    (into [:div.event-scroll {:id "event-banner"}]
          (mapv event-item event-items))))

(defn- ^{:stratum 1} theme-picker
  []
  [:div.theme-picker
   [:label {:for "theme-select"} (messages/t :layout/theme-label)]
   [:select#theme-select.theme-select
    {:onchange "window.miniforge.switchTheme(this.value)"
     :title    (messages/t :layout/theme-title)}
    (for [[value label-key] theme-options]
      [:option {:value value} (messages/t label-key)])]])

(defn- ^{:stratum 1} global-filter-bar
  []
  [:div.global-filter-bar
   [:span.global-filter-bar-label (messages/t :layout/global-filters-label)]
   [:div#global-filter-chips.filter-chips]
   [:div.filter-actions
    (clear-filters-button)
    (add-filter-button)
    (save-view-button)]])

(defn- ^{:stratum 1} sidebar-nav
  [current-pane]
  [:aside.sidebar
   (into [:nav.nav]
         (mapv #(nav-item current-pane %) sidebar-nav-items))])

(defn- ^{:stratum 1} footer-scripts
  []
  (into [[:script {:src app-script-path}]]
        (mapv (fn [path] [:script {:src path}]) filter-script-paths)))

;------------------------------------------------------------------------------ Layer 2

(defn- ^{:stratum 2} banner-right
  []
  [:div.banner-right
   ;; app.js opens the socket after load; until then it is connecting.
   [:div.ws-status
    [:span#ws-indicator.status-dot.connecting]
    [:span#ws-text.ws-text (messages/t :ws/status-connecting)]]
   (share-button)
   (theme-picker)
   (refresh-button)])

(defn- ^{:stratum 2} dashboard-shell
  [title body]
  (let [current-pane (title->pane title)]
    [:div.dashboard
     (sidebar-nav current-pane)
     (page-main title body)]))

;------------------------------------------------------------------------------ Layer 3

(defn- ^{:stratum 3} top-banner
  []
  [:header.top-banner
   [:div.banner-content
    (banner-left)
    [:div.banner-center (event-banner)]
    (banner-right)]])

;------------------------------------------------------------------------------ Layer 4

(defn- ^{:stratum 4} page-body
  [title body]
  (let [current-pane-name (name (title->pane title))]
    (into [:body {:data-current-pane current-pane-name}
           (top-banner)
           (global-filter-bar)
           (dashboard-shell title body)
           (filter-modal-container)]
          (footer-scripts))))

;------------------------------------------------------------------------------ Layer 5

(defn ^{:stratum 5} layout
  "Main page layout with htmx and WebSocket."
  [title & body]
  (page/html5
   (page-head title)
   (page-body title body)))

;------------------------------------------------------------------------------ Layer 6

(defn ^{:stratum 6} dashboard-view [state]
  (dashboard/dashboard-view layout state))

(defn ^{:stratum 6} fleet-view [fleet-state]
  (fleet/fleet-view layout fleet-state))

(defn ^{:stratum 6} train-detail-view [train]
  (fleet/train-detail-view layout train))

(defn ^{:stratum 6} dag-kanban-view [state]
  (dag/dag-kanban-view layout state))

(defn ^{:stratum 6} evidence-view [state]
  (evidence/evidence-view layout state))

(defn ^{:stratum 6} workflows-view [wfs]
  (workflows/workflows-view layout wfs))

(defn ^{:stratum 6} workflow-detail-view [workflow events]
  (workflows/workflow-detail-view layout workflow events))

(defn ^{:stratum 6} control-plane-view [agents decisions stats]
  (layout "Control Plane"
          (control-plane/control-plane-content agents decisions stats)))
