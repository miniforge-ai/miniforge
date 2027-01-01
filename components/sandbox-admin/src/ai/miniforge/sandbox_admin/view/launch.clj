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
(ns ai.miniforge.sandbox-admin.view.launch
  "Choosing a definition and reviewing the plan it resolves to."
  (:require
   [ai.miniforge.sandbox-admin.text :as text :refer [t]]
   [ai.miniforge.sandbox-admin.view.parts :as parts]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} definition [{:keys [scope csrf caller new-key]} {:keys [id version project isolation lifetimeSeconds data description]}]
  [:li
   [:span [:strong id] [:small (t :catalog/version {:version version :project (:name project)})]
    (when description [:small description])
    [:small (text/label :isolation isolation) " · " (parts/data-summary data) " · " (text/duration lifetimeSeconds)]]
   (when (contains? (:operations scope) "plan") (parts/form {:action "/plans" :csrf csrf :caller caller
                                                             :hidden {:key (new-key) :createKey (new-key) :project (:id project) :definition id :definitionVersion version}}
                                                            [:button {:aria-label (t :catalog/review-named {:id id :project (:name project)})} (t :catalog/review)]))])

(defn- ^{:stratum 0} limits [{:keys [cpuMillicores memoryMib storageMib]}]
  (t :plan/limits {:cpu cpuMillicores :memory memoryMib :storage storageMib}))

(defn- ^{:stratum 0} resolved-data
  "The dataset with everything that pins its content."
  [{:keys [fixture schemaVersion generatorVersion clock sha256] :as data}]
  [:span (parts/data-summary data)
   (for [[k v] [[:dataset/fixture fixture] [:dataset/schema schemaVersion] [:dataset/generator generatorVersion] [:dataset/clock clock]] :when v]
     [:small (t k {:value v})])
   (when sha256 [:code sha256])])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} catalog [{:keys [scope] :as context} {:keys [definitions]}]
  (parts/page
   {:scope scope :title (t :nav/catalog) :current :catalog}
   (if (seq definitions)
     [:section.panel [:ul.rows (map (partial definition context) definitions)]]
     (parts/panel (t :empty/catalog) [:p (t :empty/catalog-help)]))))

(defn ^{:stratum 1} plan
  "Everything the plan commits to, then the one control that starts it. An
   isolation level the target cannot supply withholds that control. The create
   key comes from the reviewed form, so reviewing it again cannot create twice."
  [{:keys [scope csrf caller form]} {:keys [planRef planDigest sourceRevision project isolation access data egress cost services] :as plan}]
  (parts/page
   {:scope scope :title (t :plan/title) :current :catalog}
   (when-not (:available isolation)
     (parts/notice :bad (t :plan/isolation-unavailable {:level (text/label :isolation (:requested isolation))})))
   (parts/panel (t :plan/heading {:id (:definition plan) :version (:definitionVersion plan)})
                (parts/facts :column/target (str (get-in scope [:target :name]) " · " (get-in scope [:tenant :name]))
                             :column/project (:name project)
                             :column/source [:code sourceRevision]
                             :column/isolation (text/label :isolation (:requested isolation))
                             :column/access (text/label :reach access)
                             :column/data (resolved-data data)
                             :column/lifetime (text/duration (:lifetimeSeconds plan))
                             :column/limits (limits (:limits plan))
                             :column/network (text/label :egress egress)
                             :column/preview (t (if (:preview plan) :preview/eligible :preview/disabled))
                             :column/cost (text/cost cost)
                             :column/digest [:code planDigest]))
   (parts/panel (t :services/title)
                [:ol.rows (for [{:keys [name artifact]} services] [:li [:span name] [:code artifact]])])
   (when (and (:available isolation) (contains? (:operations scope) "create"))
     (parts/form {:action "/environments" :csrf csrf :caller caller :hidden {:key (:createKey form) :planRef planRef :planDigest planDigest}}
                 [:button {:data-primary true} (t :verb/create)]))
   (when (contains? (:operations scope) "catalog") [:p [:a {:href "/catalog"} (t :plan/back)]])))
