;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.view.widget-options
  "Derive presentation choices from a screen specification and model."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} resolve-footer-segment
  "Pick the right footer segment based on model state."
  [model segments]
  (let [sel-count (count (:selected-ids model))
        visual? (:visual-anchor model)
        filtered? (:filtered-indices model)]
    (cond
      (and (pos? sel-count) (:selected segments))
      (str/replace (str (:selected segments)) "{n}" (str sel-count))

      (and visual? (:visual segments))
      (:visual segments)

      (and filtered? (:filtered segments))
      (str/replace (str (:filtered segments)) "{n}"
                   (str (count filtered?)))

      :else
      (get segments :normal ""))))

(defn ^{:stratum 0} resolve-columns
  "Resolve :flex width columns to fill remaining space.
   Accounts for 1-char inter-column gaps matching the table renderer."
  [columns cols sel-w]
  (let [total-cols (+ (count columns) (if (pos? sel-w) 1 0))
        gap-total  (max 0 (dec total-cols))
        fixed (reduce + sel-w (map (fn [c] (if (= :flex (:width c)) 0 (:width c)))
                                   columns))
        flex-count (count (filter #(= :flex (:width %)) columns))
        flex-w (if (pos? flex-count)
                 (max 10 (quot (- cols fixed gap-total) flex-count))
                 0)]
    (mapv (fn [c] (if (= :flex (:width c)) (assoc c :width flex-w) c)) columns)))

(def ^{:stratum 0} selection-column {:key :sel :header "   " :width 3})

(defn ^{:stratum 0} mark-selection
  "Mark selected items in a separate column. Leave group headings alone."
  [rows ids]
  (mapv (fn [row]
          (if (:_header? row)
            row
            (let [selected? (contains? ids (or (:_id row) (:id row)))]
              (assoc row :sel (if selected? "[x]" "[ ]")))))
        rows))

(defn ^{:stratum 0} selection-offset
  "Minimum offset needed to display the selected row."
  [selected visible-count]
  (max 0 (- (inc (or selected 0)) visible-count)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} tree-offset
  "Chat pins to the end until scrolled. Evidence follows selection."
  [model data-fn selected node-count rows]
  (let [limit (max 0 (- node-count rows))]
    (case data-fn
      :project/chat-messages (min limit (or (get-in model [:chat :scroll-offset]) limit))
      :project/evidence-tree (min limit (selection-offset selected rows))
      0)))

(comment :leave-this-here)
