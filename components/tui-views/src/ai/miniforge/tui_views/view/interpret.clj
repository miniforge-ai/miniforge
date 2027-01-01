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
(ns ai.miniforge.tui-views.view.interpret
  "Generic view-spec interpreter.

   Walks a declarative screen spec (from screens.edn) and produces a cell
   buffer by dispatching to layout primitives and widget renderers. This
   replaces per-view hand-constructed render functions with data.

   The interpreter is the 'eval' stage in the lex→parse→eval pipeline:
     screens.edn (spec) → interpret (eval) → cell buffer

   Layer 2: Depends on layout primitives and projection registry."
  (:require
   [clojure.java.io :as io]
   [clojure.edn :as edn]
   [ai.miniforge.tui-engine.interface.layout :as layout]
   [ai.miniforge.tui-engine.interface.widget :as widget]
   [ai.miniforge.tui-views.messages :as msg]
   [ai.miniforge.tui-views.palette :as palette]
   [ai.miniforge.tui-views.view.project :as project]
   [ai.miniforge.tui-views.view.widget-options :as options]
   [ai.miniforge.tui-views.views.tab-bar :as tab-bar]))

;------------------------------------------------------------------------------ Layer 0

;; Screen spec loading
(def ^{:stratum 0} screen-specs
  "Load screen specs from EDN at namespace init time."
  (-> (io/resource "config/tui/screens.edn") slurp edn/read-string))

;; Footer rendering
(defn ^{:stratum 0} render-footer
  "Render a footer node. Appends flash message if present."
  [model theme [cols rows] segments]
  (let [base (options/resolve-footer-segment model segments)
        flash (:flash-message model)
        text (str " " base (when flash (str "  │ " flash)))]
    (layout/text [cols rows] text {:fg (get theme :fg-dim :default)})))

;; Widget rendering
(defn ^{:stratum 0} render-table-widget
  "Render a table widget from spec."
  [model theme [cols rows] {:keys [data-fn columns selectable? selection-col? empty-msg]}]
  (let [project-fn (project/get-projection data-fn)
        data-raw (project-fn model)
        ;; Use mapped selection from metadata if available (e.g. temporal grouping)
        mapped-selected (some-> (meta data-raw) :mapped-selected)
        selected (or mapped-selected (:selected-idx model))
        selected-ids (get model :selected-ids #{})
        show-sel? (and selection-col? (seq selected-ids))
        sel-w (if show-sel? 3 0)
        ;; Add selection column to data if needed (skip header rows)
        data (if show-sel?
               (mapv (fn [row]
                       (if (:_header? row)
                         row
                         (assoc row :sel
                                (if (contains? selected-ids
                                               (or (:_id row) (:id row)))
                                  "[x]" "[ ]"))))
                     data-raw)
               data-raw)
        resolved-cols (cond-> []
                        show-sel? (conj {:key :sel :header "   " :width 3})
                        true (into (options/resolve-columns columns cols sel-w)))]
    (if (empty? data)
      (layout/text [cols rows]
                   (or empty-msg (msg/t :table/empty-default))
                   {:fg (if empty-msg palette/status-info (get theme :fg :default))})
      (let [visible-count (max 0 (- rows 2))
            sel (or selected 0)
            offset (if (<= (inc sel) visible-count) 0
                       (inc (- sel visible-count)))]
        (layout/table [cols rows]
                      {:columns resolved-cols :data data
                       :selected-row (when selectable? selected)
                       :offset offset
                       :header-fg (get theme :header palette/status-info)
                       :row-fg (get theme :row-fg :default)
                       :row-bg (get theme :row-bg :default)
                       :selected-fg (get theme :selected-fg :white)
                       :selected-bg (get theme :selected-bg :blue)})))))

(defn ^{:stratum 0} render-tree-widget
  "Render a tree widget from spec.
   When a :pane-id is present in the widget config, selection highlight is
   shown only when this pane is the focused pane (per-pane selection)."
  [model _theme [cols rows] {:keys [data-fn pane-id]}]
  (let [project-fn (project/get-projection data-fn)
        nodes (project-fn (assoc model :_panel-cols cols))
        expanded (or (get-in model [:detail :expanded-nodes]) #{0})
        n (count nodes)
        chat? (= data-fn :project/chat-messages)
        ;; Chat: user scroll-offset (nil = pinned to bottom), else 0
        max-scroll (max 0 (- n rows))
        scroll (if chat?
                 (let [user-offset (get-in model [:chat :scroll-offset])]
                   (if (nil? user-offset)
                     max-scroll   ;; pinned to bottom
                     (min user-offset max-scroll)))
                 0)
        ;; Per-pane selection: only show highlight on the focused pane
        focused-pane (get-in model [:detail :focused-pane] 0)
        focused? (or (nil? pane-id) (= pane-id focused-pane))
        pane-sel (when pane-id
                   (get-in model [:detail :pane-selections pane-id] 0))
        selected (if focused?
                   (or pane-sel (:selected-idx model))
                   -1)]
    (widget/tree [cols rows]
                 {:nodes nodes
                  :expanded expanded
                  :selected selected
                  :scroll-offset scroll})))

(defn ^{:stratum 0} render-kanban-widget
  "Render a kanban widget from spec."
  [model _theme [cols rows] {:keys [data-fn]}]
  (let [project-fn (project/get-projection data-fn)
        columns (project-fn model)]
    (widget/kanban [cols rows] {:columns columns})))

;; Recursive spec interpreter
(defn- ^{:stratum 0} interpret-split
  "Render both children at the sizes assigned by the split."
  [render [cols rows] {:keys [type ratio children]}]
  (let [vertical? (= type :node/split-v)
        split (if vertical? layout/split-v layout/split-h)
        fraction (if (and vertical? (= :footer ratio)) (/ (- rows 2.0) rows) ratio)]
    (split [cols rows] fraction
           #(render % (first children))
           #(render % (second children)))))

(defn- ^{:stratum 0} interpret-box
  "Interpret a box node."
  [render model theme [cols rows] {:keys [title title-fn child]}]
  (let [resolved-title (if title-fn
                         (let [ctx-fn (project/get-context title-fn)]
                           (ctx-fn model))
                         title)]
    (layout/box [cols rows]
                {:title resolved-title :border :single :fg (get theme :border :default)
                 :content-fn (fn [size] (render size child))})))

(defn ^{:stratum 0} interpret-text
  "Interpret a text node."
  [_model theme [cols rows] {:keys [content style]}]
  (layout/text [cols rows] content
               (merge {:fg (get theme :fg :default)} style)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} get-screen-spec
  "Look up a screen spec by view keyword."
  [view-kw]
  (get screen-specs view-kw))

(defn ^{:stratum 1} screen-names
  "Return all registered screen names."
  []
  (keys screen-specs))

(defn ^{:stratum 1} interpret-node
  "Interpret a single view-spec node, dispatching by :type.
   Type values are namespaced: :node/* for layout, :widget/* for widgets."
  [model theme size node]
  (letfn [(render [size node]
            (case (:type node)
              (:node/split-v :node/split-h) (interpret-split render size node)
              :node/box (interpret-box render model theme size node)
              :node/text (interpret-text model theme size node)
              :node/footer (render-footer model theme size (:segments node))
              :widget/table (render-table-widget model theme size node)
              :widget/tree (render-tree-widget model theme size node)
              :widget/kanban (render-kanban-widget model theme size node)
              (layout/text size (msg/t :node/unknown-type))))]
    (render size node)))

;------------------------------------------------------------------------------ Layer 2

;; Top-level screen rendering
(defn ^{:stratum 2} render-screen
  "Render a complete screen from its spec.
   Handles tab-bar / title-bar header + body."
  [model theme [cols rows] screen-spec]
  (let [{:keys [tab-bar title-bar body]} screen-spec]
    (layout/split-v [cols rows] (/ 2.0 rows)
      ;; Header: tab-bar or title-bar
                    (fn [[c r]]
                      (cond
                        tab-bar
                        (let [context (when-let [ctx-fn-kw (:context-fn tab-bar)]
                                        (let [ctx-fn (project/get-context ctx-fn-kw)]
                                          (ctx-fn model)))]
                          (tab-bar/render model context [c r]))

                        title-bar
                        (let [text (if-let [text-fn-kw (:text-fn title-bar)]
                                     (let [ctx-fn (project/get-context text-fn-kw)]
                                       (ctx-fn model))
                                     (msg/t :title/app-default))]
                          (layout/text [c r] text
                                       {:fg (get theme :header palette/status-info) :bold? true}))

                        :else
                        (tab-bar/render model nil [c r])))
      ;; Body
                    (fn [size]
                      (interpret-node model theme size body)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (keys screen-specs)
  (get-screen-spec :workflow-list)
  :leave-this-here)
