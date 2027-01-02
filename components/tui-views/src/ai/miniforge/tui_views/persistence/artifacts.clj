;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.persistence.artifacts
  "Normalize workflow artifacts for the detail view."
  (:require [ai.miniforge.tui-views.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} infer-artifact-type
  "Infer artifact type from map keys when :type is not set."
  [artifact]
  (cond
    (:type artifact)         (:type artifact)
    (:code/files artifact)   :code
    (:plan/tasks artifact)   :plan
    (:test/files artifact)   :test
    (:review/id artifact)    :review
    (:evidence/id artifact)  :evidence
    :else                    :unknown))

(defn ^{:stratum 0} infer-artifact-name
  "Derive a display name from artifact data."
  [artifact type]
  (or (:name artifact)
      (:code/summary artifact)
      (:plan/name artifact)
      (msg/t :artifact/typed-name {:type (name type)})))

(defn ^{:stratum 0} nested-dag-artifacts
  "Extract artifacts persisted inside DAG terminal errors/results."
  [event]
  (or (get-in event [:workflow/error-details :dag-result :artifacts])
      (mapcat #(get-in % [:dag-result :artifacts] [])
              (get-in event [:workflow/error-details :errors] []))
      []))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} normalize-artifact
  [artifact phase]
  (if (map? artifact)
    (let [type (infer-artifact-type artifact)]
      (assoc artifact
             :phase phase
             :type type
             :name (infer-artifact-name artifact type)))
    {:id artifact :phase phase :type :unknown :name (str artifact)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} append-artifacts
  [detail phase artifacts]
  (if (seq artifacts)
    (update detail :artifacts into (map #(normalize-artifact % phase) artifacts))
    detail))

(comment :leave-this-here)
