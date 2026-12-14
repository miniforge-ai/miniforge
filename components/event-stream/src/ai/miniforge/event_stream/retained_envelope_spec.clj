;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.retained-envelope-spec
  "Read N3 event envelopes with the optional-field compatibility of §2.1.1."
  (:require [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} optional-or-nil [[key properties child]]
  (let [value-schema (if (:optional properties) [:maybe child] child)]
    (conj (cond-> [key] (seq properties) (conj properties)) value-schema)))

(defn ^{:stratum 0} optional-keys
  "Return only the schema's explicitly optional top-level keys."
  [schema]
  (keep (fn [[key properties]] (when (:optional properties) key)) (m/children schema)))

(defn ^{:stratum 0} omit-optional-nils
  "Canonicalize permitted top-level nils without changing the rest of a record."
  [keys record]
  (reduce (fn [record key] (if (nil? (get record key)) (dissoc record key) record))
          record keys))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} allow-optional-nil
  "Keep the map schema's required and nested fields unchanged."
  [schema]
  (let [properties (m/properties schema)
        root (cond-> [:map] (seq properties) (conj properties))]
    (into root (map optional-or-nil) (m/children schema))))

(comment (allow-optional-nil [:map]))
