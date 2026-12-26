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

(defn ^{:stratum 0} closing
  "What `f` answers for `store`, and what closing it answers after. It is
   closed once, when `f` throws too."
  [store f]
  (let [closed (volatile! nil)
        answer (try (f store) (finally (vreset! closed (p/close store))))]
    [answer @closed]))

(defn- ^{:stratum 0} named?
  "Whether `criteria` names `row`, an artifact a query found."
  [criteria row]
  (and (some? (:artifact/id row)) (= criteria (select-keys row (keys criteria)))))

(defn ^{:stratum 0} saved-ids
  "Save each of `artifacts` in `store`: the ids it returns."
  [store artifacts]
  (mapv #(p/save store %) artifacts))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} using
  "What `f` answers for the store `open` opens, which is closed after."
  [open f]
  (first (closing (open) f)))

(defn ^{:stratum 1} first-changes
  "What a store that holds these three may do before it reads any: save
   `child` without links, save it with a new version and a new link on each
   side, and link `parent` to `late`. With each, what the store answers,
   and how it must hold the artifacts after it."
  [[parent child late]]
  (let [[parent-id child-id late-id] (map :artifact/id [parent child late])
        unlinked (apply dissoc child link-fields)
        links {:artifact/parents [(random-uuid)] :artifact/children [(random-uuid)]}
        renewed (assoc unlinked :artifact/version "2.0.0")]
    [{:change #(p/save % unlinked) :answer child-id :expected [child]}
     {:change #(p/save % (merge renewed links)) :answer child-id
      :expected [(merge renewed (merge-with into (select-keys child link-fields) links))]}
     {:change #(p/link % parent-id late-id) :answer true
      :expected [(update parent :artifact/children conj late-id) (update late :artifact/parents conj parent-id)]}]))

(defn ^{:stratum 1} artifact
  "A new artifact with `fields` over the usual ones."
  [fields]
  (merge {:artifact/id (random-uuid) :artifact/type :code :artifact/version "1.0.0" :artifact/content content}
         fields))

(defn- ^{:stratum 1} comparable
  "`artifact` with each link field as a set, and without the fields that
   list none: links have no promised order. One with a link field that is
   not a vector, or lists an id twice, equals nothing, itself included."
  [artifact]
  (reduce (fn [a field]
            (let [links (get a field)]
              (cond (not (contains? a field)) a
                    (or (not (vector? links)) (not= links (distinct links))) (assoc a field (Object.))
                    (seq links) (assoc a field (set links))
                    :else (dissoc a field))))
          artifact link-fields))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} found
  "For each of `artifacts`, 1 when a query of `store` for `criteria` finds
   it, else 0. Nil when the answer is not a vector, or holds an artifact
   twice, one that `criteria` does not name, or one that differs: from how
   it is here, or for others, from how `store` loads it."
  [store criteria artifacts]
  (let [answer (p/query store criteria)
        ids (map :artifact/id answer)
        times (frequencies ids)
        ours (into {} (map (juxt :artifact/id identity)) artifacts)
        stored (map #(or (get ours %) (p/load-artifact store %)) ids)]
    (when (and (vector? answer)
               (every? (partial named? criteria) answer)
               (every? #{1} (vals times))
               (= (map comparable stored) (map comparable answer)))
      (mapv #(get times (:artifact/id %) 0) artifacts))))

(defn ^{:stratum 2} holds?
  "Whether `store` loads `artifact` as it is here, each link listed once."
  [store artifact]
  (let [loaded (p/load-artifact store (:artifact/id artifact))]
    (and (map? loaded) (= (comparable artifact) (comparable loaded)))))
