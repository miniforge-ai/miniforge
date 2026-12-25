;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.store-conformance.trial
  "What the artifact store checks save, and how they judge what a store
   answers."
  (:require
   [ai.miniforge.artifact.interface.protocols.artifact-store :as p]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} content
  "Content with nested collections, and each kind of value EDN has a form for
   that artifacts use: a store must give all of them back."
  {:text "line\n\"quoted\" \u00e9" :numbers [0 -1 1.5] :tags #{:a :b/c}
   :id #uuid "00000000-0000-4000-8000-000000000001" :at #inst "2026-01-02T03:04:05.006Z"
   :none nil :flags {:on true "off" false}})

(def ^{:private true :stratum 0} link-fields
  "The fields that hold an artifact's links."
  [:artifact/parents :artifact/children])

(defn ^{:stratum 0} using
  "What `f` answers for the store `open` opens, which is closed after."
  [open f]
  (let [store (open)]
    (try (f store) (finally (p/close store)))))

(defn ^{:stratum 0} found
  "How often a query of `store` for `criteria` finds each of `ids`, or nil
   when its answer is not a vector."
  [store criteria ids]
  (let [answer (p/query store criteria)]
    (when (vector? answer)
      (mapv #(get (frequencies (map :artifact/id answer)) % 0) ids))))

(defn ^{:stratum 0} saved-ids
  "Save each of `artifacts` in `store`: the ids it returns."
  [store artifacts]
  (mapv #(p/save store %) artifacts))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} artifact
  "A new artifact with `fields` over the usual ones."
  [fields]
  (merge {:artifact/id (random-uuid) :artifact/type :code :artifact/version "1.0.0" :artifact/content content}
         fields))

(defn- ^{:stratum 1} comparable
  "`artifact` with each link field as how often it lists each id, and
   without the fields that list none: links have no promised order."
  [artifact]
  (reduce (fn [a field]
            (if (seq (get a field)) (update a field frequencies) (dissoc a field)))
          artifact link-fields))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} holds?
  "Whether `store` loads `artifact` as it is here, each link listed once."
  [store artifact]
  (let [loaded (p/load-artifact store (:artifact/id artifact))]
    (and (map? loaded) (= (comparable artifact) (comparable loaded)))))
