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
(ns ai.miniforge.web-dashboard.views.fleet
  "Fleet view (PR train management) components."
  (:require
   [hiccup2.core :refer [html]]
   [clojure.string :as str]
   [ai.miniforge.web-dashboard.components :as c]
   [ai.miniforge.web-dashboard.messages :as messages])
  (:import
   [java.text SimpleDateFormat]))

;------------------------------------------------------------------------------ Layer 0

;; Fleet fragments
(defn ^{:stratum 0} readiness-state-label
  "Maps readiness state keywords to human-readable labels."
  [state]
  (case state
    :merge-ready (messages/t :readiness/merge-ready)
    :ci-failing (messages/t :readiness/ci-failing)
    :changes-requested (messages/t :readiness/changes-requested)
    :merge-conflicts (messages/t :readiness/merge-conflicts)
    :policy-failing (messages/t :readiness/policy-failing)
    :dep-blocked (messages/t :readiness/dep-blocked)
    :needs-review (messages/t :readiness/needs-review)
    (if state (name state) (messages/t :readiness/unknown))))

(defn ^{:stratum 0} readiness-state-variant
  "Maps readiness state keywords to badge variant keywords."
  [state]
  (case state
    :merge-ready :success
    :ci-failing :error
    :changes-requested :warning
    :merge-conflicts :error
    :policy-failing :error
    :dep-blocked :neutral
    :needs-review :info
    :neutral))

(defn ^{:stratum 0} error-category-variant
  "Maps error category keywords to badge variant keywords."
  [cat]
  (case cat
    (:auth :auth-failure :access :not-found) :error
    (:rate-limit :rate-limited :parse :parse-error :network :network-error) :warning
    :error))

(defn ^{:stratum 0} error-category-label
  "Maps error category keywords to human-readable labels."
  [cat]
  (case cat
    :auth (messages/t :error-category/auth)
    :auth-failure (messages/t :error-category/auth)
    :access (messages/t :error-category/access)
    :not-found (messages/t :error-category/not-found)
    :rate-limit (messages/t :error-category/rate-limit)
    :rate-limited (messages/t :error-category/rate-limit)
    :parse (messages/t :error-category/parse)
    :parse-error (messages/t :error-category/parse)
    :network (messages/t :error-category/network)
    :network-error (messages/t :error-category/network)
    (if cat (name cat) (messages/t :error-category/fallback))))

(defn ^{:stratum 0} blocking-reason-line
  "Renders a blocking reason with type-appropriate variant."
  [{:keys [blocker/type blocker/message]}]
  (let [variant (case type
                  :dependency :neutral
                  :ci :error
                  :review :warning
                  :policy :error
                  :conflict :error
                  :neutral)]
    [:div.blocking-reason
     (c/badge (name type) {:variant variant})
     [:span.blocker-message (or message (messages/t :blocker/fallback-message))]]))

(defn ^{:stratum 0} fleet-data-action
  "The data-action name app.js binds for a fleet `action`, or nil."
  [action]
  (case action
    :add-repo "fleet-add-repo"
    :discover-repos "fleet-discover-repos"
    :sync-prs "fleet-sync-prs"
    :discover-sync "fleet-discover-and-sync"
    nil))

(defn ^{:stratum 0} format-sync-time
  [ts]
  (when ts
    (try
      (.format (SimpleDateFormat. "yyyy-MM-dd HH:mm:ss") ts)
      (catch Exception _ nil))))

(defn ^{:stratum 0} merge-next-control
  "Merge Next for `train`. A PR marked merging can then only become merged
   or failed, so the button names that PR in its confirmation (JS-007,
   BSEC-004) and sends its number; the server acts only while it is still
   the next ready PR. With no PR ready, a line says so instead."
  [train]
  (let [number (first (:train/ready-to-merge train))
        pr     (and number (some #(when (= number (:pr/number %)) %) (:train/prs train)))]
    (if pr
      (c/button (messages/t :fleet/btn-merge-next)
                {:variant :primary
                 :data-action "train-action"
                 :data-train-id (str (:train/id train))
                 :data-train-action "merge-next"
                 :data-pr-number (str number)
                 :data-confirm (messages/t :fleet/merge-next-confirm
                                           {:repo (:pr/repo pr)
                                            :number number
                                            :title (:pr/title pr)})})
      [:span.train-action-hint (messages/t :fleet/merge-next-none-ready)])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} sync-failure-entry
  "Renders a single sync failure entry with optional error-category badge."
  [{:keys [repo error action error-category]}]
  [:div.sync-failure
   [:span.sync-repo repo]
   [:span.sync-error error]
   (when (and action (not (str/blank? action)))
     [:span.sync-action action])
   (when error-category
     (c/badge (error-category-label error-category)
              {:variant (error-category-variant error-category)}))])

(defn ^{:stratum 1} pr-readiness-fragment
  "Renders a readiness state label with optional score."
  [{:keys [readiness/state readiness/score]}]
  [:div.pr-readiness
   (c/badge (readiness-state-label state)
            {:variant (readiness-state-variant state)})
   (when (some? score)
     [:span.readiness-score (format "%.2f" (double score))])])

(defn ^{:stratum 1} sync-status-fragment
  [last-sync]
  (if-not last-sync
    [:div.fleet-sync-status
     [:span.sync-label (messages/t :fleet/last-sync-label)]
     [:span.sync-message (messages/t :fleet/no-sync-yet)]]
    (let [status (:status last-sync)
          variant (case status
                    :success :success
                    :partial :warning
                    :failed :error
                    :neutral)
          synced (:synced last-sync 0)
          failed (:failed last-sync 0)
          ts (format-sync-time (:timestamp last-sync))]
      [:div.fleet-sync-status
       [:div.sync-topline
        [:span.sync-label (messages/t :fleet/last-sync-label)]
        (c/badge (name status) {:variant variant})
        (when ts
          [:span.sync-time ts])
        [:span.sync-counts (messages/t :fleet/sync-counts {:synced synced :failed failed})]]
       (when-let [message (:message last-sync)]
         [:div.sync-message message])
       (when (seq (:failures last-sync))
         [:div.sync-failures
          (for [{:keys [repo error action]} (:failures last-sync)]
            [:div.sync-failure
             [:span.sync-repo repo]
             [:span.sync-error error]
             [:span.sync-action action]])])])))

(defn ^{:stratum 1} train-list-fragment
  "Train list fragment for htmx updates."
  [trains]
  (html
   (if (empty? trains)
     [:div.empty-state
      [:h3 (messages/t :fleet/no-trains-heading)]
      [:p (messages/t :fleet/no-trains-body)]
      [:div.empty-actions
       [:a.btn.btn-primary.btn-md {:href "/workflows"} (messages/t :fleet/btn-run-workflow)]
       (c/button (messages/t :fleet/btn-discover-sync) {:variant :secondary
                                                        :data-action (fleet-data-action :discover-sync)})]]
     [:div.train-table
      [:table.fleet-table
       [:thead
        [:tr
         [:th (messages/t :fleet/col-train-name)]
         [:th (messages/t :table/status-header)]
         [:th (messages/t :fleet/col-prs)]
         [:th (messages/t :readiness/merge-ready)]
         [:th (messages/t :blocker/fallback-message)]
         [:th (messages/t :fleet/col-progress)]]]
       [:tbody
        (for [train trains]
          (let [readiness-summary (:train/readiness-summary train)
                blocked-details (:train/blocking-details train)]
            [:tr.train-row {:data-action "follow-row-link"}
             [:td.train-name
              [:a.train-row-link {:href (str "/train/" (:train/id train))} (:train/name train)]]
             [:td (c/badge (name (:train/status train))
                           {:variant (case (:train/status train)
                                       :merged :success
                                       :merging :info
                                       :failed :error
                                       :reviewing :warning
                                       :neutral)})]
             [:td.train-stat (count (:train/prs train))]
             [:td.train-stat
              [:div (count (:train/ready-to-merge train))]
              [:div.train-substat
               (messages/t :fleet/merge-ready-count
                           {:count (get readiness-summary :merge-ready 0)})]]
             [:td.train-stat
              [:div (count (:train/blocking-prs train))]
              (when (seq blocked-details)
                [:div.train-substat
                 (for [{:keys [pr/number blocking/reasons]} (take 2 blocked-details)]
                   [:div.blocking-line
                    (str "#" number ": "
                         (or (first reasons) (messages/t :blocker/fallback-message)))])])]
             [:td.train-progress
              (c/progress-bar
               (int (* 100 (/ (count (filter #(= :merged (:pr/status %)) (:train/prs train)))
                              (max 1 (count (:train/prs train))))))
               {:variant (if (seq (:train/blocking-prs train)) :error :success)})]]))]]])))

;; Train detail view
(defn ^{:stratum 1} train-detail-view
  "Detailed view of a single PR train. On a body `refresh` event, which
   app.js fires after a train action, the detail reloads itself from its
   own page. The error view keeps the `.train-detail` wrapper, so a reload
   that finds an error shows it rather than swapping in nothing."
  [layout train]
  (if (:error train)
    (layout :fleet (messages/t :status/error) [:div.train-detail [:div.error (:error train)]])
    (layout :fleet (messages/t :fleet/train-detail-title {:name (:train/name train)})
            [:div.train-detail {:hx-get     (str "/train/" (:train/id train))
                                :hx-trigger "refresh from:body"
                                :hx-select  ".train-detail"
                                :hx-swap    "outerHTML"}
             [:div.train-detail-header
              [:div.train-info
               [:h2 (:train/name train)]
               [:p.train-description (:train/description train)]]
              [:div.train-actions
               (c/button (messages/t :cp/btn-pause)
                         {:variant :ghost
                          :data-action "train-action"
                          :data-train-id (str (:train/id train))
                          :data-train-action "pause"})
               (merge-next-control train)]]

             [:div.train-detail-grid
       ;; PR list
              [:section.prs-section
               [:h3 (messages/t :fleet/prs-heading)]
               [:div.pr-list
                (for [pr (sort-by :pr/merge-order (:train/prs train))]
                  [:div.pr-card {:class (name (:pr/status pr))}
                   [:div.pr-header
                    [:span.pr-number (str "#" (:pr/number pr))]
                    [:span.pr-repo (:pr/repo pr)]
                    (c/badge (name (:pr/status pr)))]
                   [:div.pr-title (:pr/title pr)]
                   [:div.pr-details
                    [:span.pr-ci (messages/t :fleet/pr-ci {:status (name (:pr/ci-status pr))})]
                    (when-let [readiness (:pr/readiness pr)]
                      [:span.pr-readiness
                       (messages/t :fleet/pr-readiness
                                   {:label (readiness-state-label (:readiness/state readiness))
                                    :score (format "%.2f" (double (:readiness/score readiness)))})])
                    (when (seq (:pr/depends-on pr))
                      [:span.pr-deps
                       (messages/t :fleet/pr-depends
                                   {:deps (str/join ", " (:pr/depends-on pr))})])
                    (when (seq (:pr/blocking-reasons pr))
                      [:span.pr-blockers
                       (messages/t :fleet/pr-blockers
                                   {:reasons (str/join " | " (:pr/blocking-reasons pr))})])]])]]

       ;; Merge graph
              [:section.graph-section
               [:h3 (messages/t :fleet/merge-order-heading)]
               [:div.merge-graph
                (for [[idx pr] (map-indexed vector (sort-by :pr/merge-order (:train/prs train)))]
                  [:div.graph-node
                   [:div.node-order (str (inc idx))]
                   [:div.node-content
                    [:span.node-number (str "#" (:pr/number pr))]
                    [:span.node-status (c/status-dot (:pr/status pr))]]])]]]])))

;------------------------------------------------------------------------------ Layer 2

;; Fleet list view
(defn ^{:stratum 2} fleet-view
  "Fleet management view showing all PR trains."
  [layout fleet-state]
  (layout :fleet (messages/t :layout/nav-pr-fleet)
          [:div.fleet-view
           [:div.fleet-header.aggregate-header
            [:div.fleet-title-row
             [:div.fleet-summary
              [:span.train-count
               (messages/t :fleet/summary-trains
                           {:count (get-in fleet-state [:summary :active-trains] 0)})]
              [:span.summary-divider "•"]
              [:span.pr-count
               (messages/t :pr/count
                           {:count (get-in fleet-state [:summary :total-prs] 0)})]
              [:span.summary-divider "•"]
              [:span.repo-count
               (messages/t :fleet/summary-repos-with-prs
                           {:count (get-in fleet-state [:summary :repos] 0)})]
              [:span.summary-divider "•"]
              [:span.repo-count
               (messages/t :fleet/summary-configured
                           {:count (get-in fleet-state [:summary :configured-repos] 0)})]]
             [:div.fleet-actions
              [:a.btn.btn-primary.btn-md {:href "/workflows"
                                          :title (messages/t :fleet/btn-run-workflow-title)}
               (messages/t :fleet/btn-run-workflow)]
              (c/button (messages/t :fleet/btn-add-repo)
                        {:variant :secondary
                         :data-action (fleet-data-action :add-repo)
                         :title (messages/t :fleet/btn-add-repo-title)})
              (c/button (messages/t :fleet/btn-discover-repos)
                        {:variant :secondary
                         :data-action (fleet-data-action :discover-repos)
                         :title (messages/t :fleet/btn-discover-repos-title)})
              (c/button (messages/t :fleet/btn-sync-prs)
                        {:variant :secondary
                         :data-action (fleet-data-action :sync-prs)
                         :title (messages/t :fleet/btn-sync-prs-title)})]]
            (sync-status-fragment (:last-sync fleet-state))
            [:div.pane-filter-toolbar
             [:div#filter-chips.filter-chips]
             [:div.filter-actions
              [:button.btn.btn-sm.btn-ghost.filter-add
               {:hx-get "/api/filter-fields?scope=local&pane=fleet"
                :hx-target "#filter-modal-container"
                :hx-swap "innerHTML"
                :title (messages/t :filter/add-pane-title)}
               (messages/t :action/filter)]]]]
           [:div#trains-section
            {:hx-get "/api/trains"
             :hx-trigger "refresh from:body, every 5s"
             :hx-swap "innerHTML"
             :data-filter-refresh "true"}
            (train-list-fragment (:trains fleet-state))]]))
