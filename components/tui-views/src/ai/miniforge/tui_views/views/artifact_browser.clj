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
(ns ai.miniforge.tui-views.views.artifact-browser
  "Artifact browser -- N5 Section 3.2.4.

   Shows workflow artifacts in a table with drill-down:
   - Type (plan, code, test, review, evidence)
   - Name / path
   - Size
   - Status"
  (:require
   [ai.miniforge.tui-engine.interface.layout :as layout]
   [ai.miniforge.tui-views.messages :as msg]
   [ai.miniforge.tui-views.palette :as palette]))

;------------------------------------------------------------------------------ Layer 0

;; Rendering
(defn ^{:stratum 0} render
  "Render the artifact browser.
   model: full app model
   [cols rows]: available screen area"
  [model [cols rows]]
  (let [artifacts (get-in model [:detail :artifacts] [])
        selected (:selected-idx model)]
    (layout/split-v [cols rows] (/ 2.0 rows)
      ;; Title bar
                    (fn [[c r]]
                      (layout/text [c r] (msg/t :artifact/browser-title)
                                   {:fg palette/status-info :bold? true}))
      ;; Content + footer
                    (fn [[c r]]
                      (layout/split-v [c r] (/ (- r 2.0) r)
          ;; Table
                                      (fn [[tc tr]]
                                        (if (empty? artifacts)
                                          (layout/box [tc tr]
                                                      {:title (msg/t :artifact/title) :border :single :fg :default
                                                       :content-fn
                                                       (fn [[ic ir]]
                                                         (layout/text [ic ir] (msg/t :artifact/none-yet)
                                                                      {:fg :default}))})
                                          (layout/box [tc tr]
                                                      {:title (msg/t :artifact/box-title {:count (count artifacts)})
                                                       :border :single :fg :default
                                                       :content-fn
                                                       (fn [[ic ir]]
                                                         (let [visible-count (max 0 (- ir 2))
                                                               offset (let [sel (or selected 0)]
                                                                        (if (<= (inc sel) visible-count) 0
                                                                            (inc (- sel visible-count))))]
                                                           (layout/table [ic ir]
                                                                         {:columns [{:key :type :header (msg/t :artifact/col-type) :width 10}
                                                                                    {:key :name :header (msg/t :artifact/col-name) :width (max 10 (- ic 35))}
                                                                                    {:key :size :header (msg/t :artifact/col-size) :width 8}
                                                                                    {:key :status :header (msg/t :artifact/col-status) :width 8}]
                                                                          :data (mapv (fn [a]
                                                                                        {:type (some-> (:type a) name)
                                                                                         :name (or (:name a) (:path a) (msg/t :artifact/unnamed))
                                                                                         :size (get a :size "-")
                                                                                         :status (some-> (:status a) name)})
                                                                                      artifacts)
                                                                          :selected-row selected
                                                                          :offset offset})))})))
          ;; Footer
                                      (fn [[fc fr]]
                                        (layout/text [fc fr]
                                                     (msg/t :artifact/footer)
                                                     {:fg :default})))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  :leave-this-here)
