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
(ns ai.miniforge.tui-views.views.repo-manager
  "Repo manager view -- add/remove repositories from the fleet.

   Shows configured fleet repos or browse-mode remote repos.
   Supports selection for batch add/remove operations."
  (:require
   [ai.miniforge.tui-engine.interface.layout :as layout]
   [ai.miniforge.tui-views.messages :as msg]
   [ai.miniforge.tui-views.model :as model]
   [ai.miniforge.tui-views.palette :as palette]))

;------------------------------------------------------------------------------ Layer 0

;; Rendering helpers
(defn ^{:stratum 0} source-label [model]
  (if (= :browse (:repo-manager-source model))
    (msg/t :repo/source-browse)
    (msg/t :repo/source-fleet-label)))

(defn ^{:stratum 0} format-repo-row [repo selected-ids]
  (let [selected? (contains? (or selected-ids #{}) repo)]
    {:marker (if selected? "●" " ")
     :repo repo}))

(defn ^{:stratum 0} view-number
  "1-based view number for the tab bar display."
  []
  (let [idx (.indexOf ^java.util.List model/top-level-views :repo-manager)]
    (when (>= idx 0) (inc idx))))

(defn ^{:stratum 0} auto-scroll-offset
  "Compute scroll offset so selected-idx is always visible within visible-count rows."
  [selected-idx visible-count]
  (let [sel (or selected-idx 0)]
    (if (<= (inc sel) visible-count)
      0
      (inc (- sel visible-count)))))

(defn ^{:stratum 0} render-footer [model [cols rows]]
  (let [source (if (= :browse (:repo-manager-source model)) :browse :fleet)]
    (layout/text [cols rows]
                 (if (= :browse source)
                   (msg/t :repo/footer-browse)
                   (msg/t :repo/footer-fleet))
                 {:fg :default})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} render-title-bar [model [cols rows]]
  (let [items (model/repo-manager-items model)
        vnum (view-number)
        label (msg/t :repo/manager-bar {:index vnum
                                        :source (source-label model)
                                        :count (count items)})]
    (layout/text [cols rows] label
                 {:fg palette/status-info :bold? true})))

(defn ^{:stratum 1} render-table [items selected selected-ids [cols rows]]
  (if (empty? items)
    (layout/text [cols rows] (msg/t :repo/empty)
                 {:fg :default})
    (let [visible-count (max 0 (- rows 2))
          offset (auto-scroll-offset selected visible-count)]
      (layout/table [cols rows]
                    {:columns [{:key :marker :header " " :width 2}
                               {:key :repo :header (msg/t :fleet/col-repo) :width (max 10 (- cols 8))}]
                     :data (mapv #(format-repo-row % selected-ids) items)
                     :selected-row selected
                     :offset offset}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} render
  "Render the repo manager view.
   model: full app model
   [cols rows]: available screen area"
  [model [cols rows]]
  (let [items (model/repo-manager-items model)
        selected (:selected-idx model)
        selected-ids (:selected-ids model)]
    (layout/split-v [cols rows] (/ 2.0 rows)
                    (fn [size] (render-title-bar model size))
                    (fn [[c r]]
                      (layout/split-v [c r] (/ (- r 2.0) r)
                                      (fn [size] (render-table items selected selected-ids size))
                                      (fn [size] (render-footer model size)))))))
