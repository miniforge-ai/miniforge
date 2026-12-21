;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.ledger-store.conformance.trial
  "What the ledger store checks write, and how they judge a store's
   answers. No detail holds an entry or an anomaly."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as ledger])
  (:import
   [java.time Instant]
   [java.util.concurrent CountDownLatch]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refused
  "What `:write-as-other!` returns when the target refused the write."
  :access/refused)

(def ^{:stratum 0} writers
  "How many writers race for one revision."
  8)

(def ^{:stratum 0} race-timeout-ms
  "How long the writers of one race may take together."
  60000)

(defn ^{:stratum 0} new-key
  "A key nothing has written, of the kinds every store takes."
  []
  [:ledger-conformance (random-uuid) "key" 1])

(defn ^{:stratum 0} entry
  "Entry `n`, holding each kind of value callers keep in a ledger."
  [n]
  {:conformance/n n
   :conformance/id (random-uuid)
   :conformance/at (Instant/ofEpochMilli 1765000000123)
   :conformance/text "line one\nline \"two\" é 漢 😀"
   :conformance/nested {"list" '(1 2.5 nil true) :set #{:a 'b} [1 2] {}}})

(defn ^{:stratum 0} outcome
  "What `answer` was: `:written`, `:conflict`, `:unavailable`, or
   `:other`."
  [answer]
  (case (anomaly/subtype answer)
    :anomalies.agent-environment/ledger-conflict :conflict
    :anomalies.agent-environment/ledger-unavailable :unavailable
    (if (integer? (:ledger/revision answer)) :written :other)))

(defn ^{:stratum 0} rows
  "`store`'s rows for `ks`, as a map from key to what `read-entry` gives.
   A key listed twice gives nil, which equals no such map, and so does an
   answer that is no listing."
  [store ks]
  (let [answer (ledger/entries store)
        listed (when (sequential? answer) (filter (comp (set ks) :ledger/key) answer))]
    (when (and listed (or (empty? listed) (apply distinct? (map :ledger/key listed))))
      (into {} (map (juxt :ledger/key #(dissoc % :ledger/key))) listed))))

(defn ^{:stratum 0} write-all!
  "Write `entries` under `k` in turn, each at the revision the one before
   was given. The revisions, nil for a write the store refused."
  [store k entries]
  (rest (reductions (fn [revision e] (:ledger/revision (ledger/write-entry! store k revision e)))
                    nil entries)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} answers-in-time
  "What each of a race's futures gave within the race's time, or nil."
  [contests]
  (let [deadline (+ (System/currentTimeMillis) race-timeout-ms)]
    (mapv #(deref % (max 0 (- deadline (System/currentTimeMillis))) nil) contests)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} race
  "Every writer writes its own entry under `k` at `revision`, all let go at
   once, over each of `stores` in turn. `[entry answer]` for each, where a
   writer stopped at the deadline has neither."
  [stores k revision]
  (let [ready (CountDownLatch. writers)
        contest (fn [n store]
                  (let [mine (entry n)]
                    (future
                      (.countDown ready)
                      (.await ready)
                      [mine (ledger/write-entry! store k revision mine)])))
        contests (mapv contest (range writers) (cycle stores))]
    (try
      (answers-in-time contests)
      (finally (run! future-cancel contests)))))

(comment
  (outcome {:ledger/revision 1}))
