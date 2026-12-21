;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-resume.definition
  "Read the recorded definition selector without treating a display title as a registry key.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private workflow-type-identifier-re
  "Reject human titles before turning a recorded name into a registry key."
  #"^[A-Za-z][A-Za-z0-9._+!?*<>=-]*$")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} selector [value]
  (cond
    (and (keyword? value) (nil? (namespace value))
         (re-matches workflow-type-identifier-re (name value))) value
    (and (string? value) (re-matches workflow-type-identifier-re value)) (keyword value)
    :else nil))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} candidate-workflow-type [spec]
  (or (selector (:workflow-type spec)) (selector (:workflow/id spec)) (selector (:name spec))))

(comment (candidate-workflow-type {}))
