;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.update.search-inputs
  "Workflow search fields and matches in projected detail lines."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} search-lines
  "Find line indices matching query in a vector of strings.
   Returns vector of {:line-idx N :text line}."
  [lines query]
  (let [q (str/lower-case query)]
    (into []
          (keep-indexed
           (fn [idx line]
             (when (str/includes? (str/lower-case (or line "")) q)
               {:line-idx idx :text line})))
          lines)))

(def ^{:stratum 0} workflow-field-names
  "Recognized field qualifiers for workflow search."
  #{"status" "name" "phase" "error"})

(defn ^{:stratum 0} workflow-field-value
  "Extract the string value for a field from a workflow."
  [wf field-kw]
  (case field-kw
    :status (some-> (:status wf) name)
    :name   (:name wf)
    :phase  (some-> (:phase wf) name)
    :error  (get wf :error "")
    ""))

(comment (workflow-field-value {} :name))
