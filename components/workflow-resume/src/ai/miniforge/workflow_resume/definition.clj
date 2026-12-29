;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-resume.definition
  "Read the recorded definition selector and version.
   A display title is not a registry key, and \"latest\" is not a version.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private workflow-type-identifier-re
  "Reject human titles before turning a recorded name into a registry key."
  #"^[A-Za-z][A-Za-z0-9._+!?*<>=-]*$")

(def ^{:stratum 0} ^:private unnamed-versions
  "Version values that name no definition: the loader resolves them to the newest one."
  #{"latest" :latest})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} selector [value]
  (cond
    (and (keyword? value) (nil? (namespace value))
         (re-matches workflow-type-identifier-re (name value))) value
    (and (string? value) (re-matches workflow-type-identifier-re value)) (keyword value)
    :else nil))

(defn ^{:stratum 1} named-version
  "The definition version the recorded spec names, or nil when it names none or \"latest\"."
  [spec]
  (let [version (:version spec)]
    (when-not (contains? unnamed-versions version)
      version)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} candidate-workflow-type [spec]
  (or (selector (:workflow-type spec)) (selector (:workflow/id spec)) (selector (:name spec))))

(comment (candidate-workflow-type {}))
