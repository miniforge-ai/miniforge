;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-read
  "Reading one published artifact back from its storage."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
            [ai.miniforge.artifact.publication-boundary :as boundary :refer [failure]]
            [ai.miniforge.artifact.publication-record :as record]
            [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} decoded [bytes id]
  (boundary/call-with-exception-handling id :fault :publication/read-failed
                                         #(let [value (record/decode bytes)]
                                            (if (and (schema/valid-artifact? value) (= id (:artifact/id value)))
                                              value
                                              (failure :fault :publication/read-failed id)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-record [storage id]
  (let [stored (storage/read-record storage id)]
    (if (or (nil? stored) (anomaly/anomaly? stored))
      stored
      (decoded stored id))))
