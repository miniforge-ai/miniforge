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
(ns ai.miniforge.web-dashboard.views.evidence
  "Evidence artifacts view for audit trails."
  (:require
   [ai.miniforge.web-dashboard.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

;; Evidence fragments
(defn ^{:stratum 0} status-badge [status]
  (let [label (if (keyword? status) (name status) (str status))]
    [:span.wf-badge {:class (str "badge-" label)} label]))

(defn ^{:stratum 0} train-evidence-item [train]
  [:div.evidence-item
   [:div.evidence-info
    [:h4 (:train-name train)]
    [:span.evidence-meta
     (str (msg/t :pr/count {:count (:pr-count train)})
          (when (:has-evidence train) (str " | " (msg/t :evidence/evidence-available))))]]
   (when (:has-evidence train)
     [:a.btn.btn-sm.btn-ghost
      {:href (str "/api/evidence/" (:evidence-bundle-id train))}
      (msg/t :evidence/view-bundle)])])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} workflow-evidence-item [wf]
  [:div.evidence-item
   [:div.evidence-info
    [:h4 (:workflow-name wf)]
    [:span.evidence-meta
     (status-badge (:status wf))
     (when (:completed-at wf)
       (str " " (msg/t :evidence/completed-at {:timestamp (:completed-at wf)})))]]
   [:div.evidence-actions
    (if (:has-evidence wf)
      [:a.btn.btn-sm.btn-ghost
       {:href (str "/api/evidence/" (:evidence-bundle-id wf))}
       (msg/t :evidence/view-bundle)]
      [:span.evidence-pending (msg/t :evidence/pending)])]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} evidence-list-fragment
  "Evidence list fragment for htmx updates.
   Accepts either a vector (legacy: train items only) or a map with :trains and :workflows."
  [state]
  (let [trains (if (map? state) (:trains state) state)
        workflows (when (map? state) (:workflows state))
        has-items (or (seq trains) (seq workflows))]
    (if-not has-items
      [:div.empty-state
       [:h3 (msg/t :evidence/none-heading)]
       [:p (msg/t :evidence/none-body)]]
      [:div.evidence-list
       (when (seq workflows)
         (list
          [:h3.evidence-section-title (msg/t :evidence/workflow-section)]
          (for [wf workflows]
            (workflow-evidence-item wf))))
       (when (seq trains)
         (list
          [:h3.evidence-section-title (msg/t :evidence/train-section)]
          (for [train trains]
            (train-evidence-item train))))])))

;------------------------------------------------------------------------------ Layer 3

;; Evidence view
(defn ^{:stratum 3} evidence-view
  "Evidence artifacts view."
  [layout state]
  (layout :evidence (msg/t :layout/nav-evidence)
          [:div.evidence-view
           [:div.evidence-header.aggregate-header
            [:div.evidence-title-group
             [:h2 (msg/t :evidence/bundles-heading)]
             [:p.subtitle (msg/t :evidence/bundles-subtitle)]]
            [:div.pane-filter-toolbar
             [:div#filter-chips.filter-chips]
             [:div.filter-actions
              [:button.btn.btn-sm.btn-ghost.filter-add
               {:hx-get "/api/filter-fields?scope=local&pane=evidence"
                :hx-target "#filter-modal-container"
                :hx-swap "innerHTML"
                :title (msg/t :filter/add-pane-title)}
               (msg/t :action/filter)]]]]
           [:div#evidence-content
            {:hx-get "/api/evidence/list"
             :hx-trigger "refresh from:body, every 10s"
             :hx-swap "innerHTML"
             :data-filter-refresh "true"}
            (evidence-list-fragment state)]]))
