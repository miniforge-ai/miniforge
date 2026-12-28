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
(ns ai.miniforge.tui-views.views.pr-fleet
  "PR Fleet view -- shows all tracked pull requests across repositories.

   Displays a table of PRs with title, readiness score, risk level,
   CI status, and repo information."
  (:require
   [ai.miniforge.tui-engine.interface.layout :as layout]
   [ai.miniforge.tui-views.messages :as msg]
   [ai.miniforge.tui-views.palette :as palette]
   [ai.miniforge.tui-views.update.navigation :as nav]))

;------------------------------------------------------------------------------ Layer 0

;; Rendering helpers
(defn ^{:stratum 0} risk-indicator [risk]
  (case risk
    :low         (msg/t :risk/low)
    :medium      (msg/t :risk/medium)
    :high        (msg/t :risk/high)
    :unevaluated (msg/t :risk/unevaluated)
    (msg/t :risk/none)))

(defn ^{:stratum 0} readiness-bar [readiness cols]
  (let [pct (int (* (or readiness 0) 100))
        bar-width (max 1 (- cols 5))
        filled (int (* bar-width (or readiness 0)))]
    (str (apply str (repeat filled "█"))
         (apply str (repeat (- bar-width filled) "░"))
         (msg/t :fleet/readiness-pct {:pct pct}))))

(defn ^{:stratum 0} render-title-bar [[cols rows]]
  (layout/text [cols rows] (msg/t :fleet/title)
               {:fg palette/status-info :bold? true}))

(defn ^{:stratum 0} auto-scroll-offset
  "Compute scroll offset so selected-idx is always visible within visible-count rows."
  [selected-idx visible-count]
  (let [sel (or selected-idx 0)]
    (if (<= (inc sel) visible-count)
      0
      (inc (- sel visible-count)))))

(defn ^{:stratum 0} render-footer [flash-message [cols rows]]
  (layout/text [cols rows]
               (str (msg/t :fleet/footer)
                    (when flash-message (str (msg/t :fleet/flash-prefix) flash-message)))
               {:fg :default}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} format-pr-row [pr cols]
  {:title (get pr :pr/title (msg/t :pr/untitled))
   :repo  (get pr :pr/repo "")
   :readiness (readiness-bar (:pr/readiness pr) (min 15 (max 8 (quot cols 6))))
   :risk (risk-indicator (:pr/risk pr))})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} render-table [pr-items selected [cols rows]]
  (if (empty? pr-items)
    (layout/text [cols rows] (msg/t :fleet/empty)
                 {:fg :default})
    (let [title-width (max 10 (- cols 60))
          visible-count (max 0 (- rows 2))
          offset (auto-scroll-offset selected visible-count)]
      (layout/table [cols rows]
                    {:columns [{:key :title :header (msg/t :fleet/col-title) :width title-width}
                               {:key :repo :header (msg/t :fleet/col-repo) :width 25}
                               {:key :readiness :header (msg/t :fleet/col-readiness) :width 18}
                               {:key :risk :header (msg/t :fleet/col-risk) :width 6}]
                     :data (mapv #(format-pr-row % cols) pr-items)
                     :selected-row selected
                     :offset offset}))))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} render
  "Render the PR fleet view.
   model: full app model
   [cols rows]: available screen area"
  [model [cols rows]]
  (let [pr-items (nav/visible-prs model)
        selected (:selected-idx model)
        flash (:flash-message model)]
    (layout/split-v [cols rows] (/ 2.0 rows)
                    (fn [size] (render-title-bar size))
                    (fn [[c r]]
                      (layout/split-v [c r] (/ (- r 2.0) r)
                                      (fn [size] (render-table pr-items selected size))
                                      (fn [size] (render-footer flash size)))))))
