;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-fixtures
  (:require [ai.miniforge.file-durability.record-reply :as reply])
  (:import [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} id "00000000-0000-0000-0000-000000000001")

(def ^{:stratum 0} original (.getBytes "first" StandardCharsets/UTF_8))

(def ^{:stratum 0} replacement (.getBytes "second" StandardCharsets/UTF_8))

(defn ^{:stratum 0} content [bytes]
  (:record/content (reply/snapshot :observed bytes)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} request
  ([operation] (request operation {}))
  ([operation overrides]
   (merge (cond-> {:record/id id
                   :record/operation operation}
            (not= :read operation) (assoc :record/content (content original))
            (= :compare-and-write operation) (assoc :record/expected :absent))
          overrides)))

(comment (request :read))
