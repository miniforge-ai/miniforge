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
(ns ai.miniforge.tui-views.update.selection
  "Selection manipulation -- multi-select and visual mode.

   Pure functions for managing selected-ids set. Provides toggle,
   visual range selection, select-all, and clear operations.
   Layers 0-4 (over the 3-layer budget; Wave 2 namespace-split candidate)."
  (:require
   [ai.miniforge.tui-views.model :as model]
   [ai.miniforge.tui-views.update.navigation :as nav]))

;------------------------------------------------------------------------------ Layer 0

;; Filtered index resolution
(defn ^{:stratum 0} raw-index
  "Map a cursor index to a raw list index, respecting filtered-indices.
   When a search filter is active, cursor index n refers to the nth visible
   item, not the nth item in the raw vector."
  [model idx]
  (if-let [fi (:filtered-indices model)]
    (let [sorted-fi (vec (sort fi))]
      (get sorted-fi idx))
    idx))

(defn ^{:stratum 0} pr-id
  "Extract selectable ID [repo, number] from a PR map."
  [pr]
  (when pr [(:pr/repo pr) (:pr/number pr)]))

;; Individual toggle
(defn ^{:stratum 0} toggle-id
  "Add id to set if absent, remove if present."
  [ids id]
  (let [ids (or ids #{})]
    (if (contains? ids id) (disj ids id) (conj ids id))))

(defn ^{:stratum 0} exit-visual-mode
  "Clear visual anchor without clearing selections."
  [model]
  (assoc model :visual-anchor nil))

(defn ^{:stratum 0} clear-selection
  "Clear all selections and exit visual mode."
  [model]
  (assoc model :selected-ids #{} :visual-anchor nil))

;; Query helpers
(defn ^{:stratum 0} has-selection?
  "True if any items are selected."
  [model]
  (boolean (seq (:selected-ids model))))

(defn ^{:stratum 0} selection-count
  "Number of currently selected items."
  [model]
  (count (:selected-ids model)))

;------------------------------------------------------------------------------ Layer 1

;; ID resolution
(defn ^{:stratum 1} item-at
  "Get the item at cursor idx, resolving through filtered-indices.
   Returns nil if index is out of bounds."
  [model items idx]
  (when-let [raw-idx (raw-index model idx)]
    (get items raw-idx)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} item-id-at
  "Get the selectable ID for the item at the given index in the current view.
   Respects filtered-indices when active.
   Returns nil if index is out of bounds."
  [model idx]
  (case (:view model)
    :workflow-list
    (:id (item-at model (:workflows model) idx))

    :pr-fleet
    (pr-id (item-at model (:pr-items model) idx))

    :artifact-browser
    (when (item-at model (get-in model [:detail :artifacts] []) idx)
      [:artifact (raw-index model idx)])

    :train-view
    (let [prs (vec (sort-by :pr/merge-order
                            (get-in model [:detail :selected-train :train/prs] [])))]
      (pr-id (item-at model prs idx)))

    :repo-manager
    (item-at model (model/repo-manager-items model) idx)

    nil))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} current-item-id
  "Get ID of item at cursor position."
  [model]
  (item-id-at model (:selected-idx model)))

(defn ^{:stratum 3} update-visual-selection
  "Recompute selected-ids from visual anchor to current cursor.
   No-op when visual-anchor is nil -- safe to call after every j/k."
  [model]
  (if-let [anchor (:visual-anchor model)]
    (let [lo (min anchor (:selected-idx model))
          hi (max anchor (:selected-idx model))
          ids (set (keep #(item-id-at model %) (range lo (inc hi))))]
      (assoc model :selected-ids ids))
    model))

;; Bulk operations
(defn ^{:stratum 3} select-all
  "Select all items in current list."
  [model]
  (let [cnt (nav/list-count model)
        ids (set (keep #(item-id-at model %) (range cnt)))]
    (assoc model :selected-ids ids)))

;------------------------------------------------------------------------------ Layer 4

(defn ^{:stratum 4} toggle-selection
  "Toggle selection of item at cursor, then advance cursor down.
   Standard TUI multi-select pattern (like mc/ranger)."
  [model]
  (if-let [id (current-item-id model)]
    (-> model
        (update :selected-ids toggle-id id)
        (nav/navigate-down))
    model))

(defn ^{:stratum 4} select-down
  "Select the item at cursor and move down. Shift+Arrow-Down behavior:
   extends selection by one item downward (word-processor style)."
  [model]
  (if-let [id (current-item-id model)]
    (-> model
        (update :selected-ids (fnil conj #{}) id)
        (nav/navigate-down))
    model))

(defn ^{:stratum 4} select-up
  "Select the item at cursor and move up. Shift+Arrow-Up behavior:
   extends selection by one item upward (word-processor style)."
  [model]
  (if-let [id (current-item-id model)]
    (-> model
        (update :selected-ids (fnil conj #{}) id)
        (nav/navigate-up))
    model))

;; Visual mode
(defn ^{:stratum 4} enter-visual-mode
  "Set visual anchor at current cursor position."
  [model]
  (let [id (current-item-id model)]
    (-> model
        (assoc :visual-anchor (:selected-idx model))
        (assoc :selected-ids (if id #{id} #{})))))

(defn ^{:stratum 4} effective-ids
  "Return selected IDs for batch operation.
   If nothing selected, return the single cursor item ID wrapped in a set."
  [model]
  (if (has-selection? model)
    (:selected-ids model)
    (if-let [id (current-item-id model)]
      #{id}
      #{})))
