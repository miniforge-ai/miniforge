;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.failure-classifier.terminal
  "Only taxonomy values can accompany a terminal failure class."
  (:require [ai.miniforge.failure-classifier.classifier :as classifier]
            [ai.miniforge.failure-classifier.taxonomy :as taxonomy]
            [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} attribution [record]
  (when (and (map? record)
             (taxonomy/dependency-failure? record)
             (schema/valid? taxonomy/DependencyAttribution record))
    (select-keys record [:failure/source :failure/vendor
                         :dependency/class :dependency/retryability])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} event-options [context]
  (let [context (cond-> context
                  (not (string? (:error/message context))) (dissoc :error/message))
        record (classifier/classify-failure-record context)
        facts (attribution record)
        failure-class (if-some [fc (:failure/class record)] fc (classifier/classify-failure context))]
    (cond-> {:failure/class failure-class}
      facts (assoc :failure/attribution facts))))

(comment
  (event-options {:error/message "GitHub 503"}))
