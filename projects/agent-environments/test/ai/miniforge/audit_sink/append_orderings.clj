;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.append-orderings
  "What appends made at once leave in a sink, in an order the caller
   chooses, in a random one, or in every one."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.interface :as audit-sink]
   [ai.miniforge.audit-sink.interface.protocol :as protocol]
   [ai.miniforge.audit-sink.turns :as turns]
   [ai.miniforge.ledger-store.interface :as ledger-store])
  (:import
   (java.util Random)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} most-tries
  "How often a caller here tries an append that claimed nothing: more than
   three appends at once can need."
  7)

(defn- ^{:stratum 0} subtype [answer] (when (anomaly/anomaly? answer) (anomaly/subtype answer)))

(defn ^{:stratum 0} random-order
  "A `choose` that gives the same order each time for one `seed`."
  [seed]
  (let [random (Random. seed)]
    (fn [options] (.nextInt random (int options)))))

(defn- ^{:stratum 0} next-path
  "The choices that lead to the ordering after `path`, the `[choice
   options]` of the last one; nil after the last ordering."
  [path]
  (when-let [[[choice] & before] (seq (drop-while (fn [[choice options]] (= (inc choice) options)) (rseq path)))]
    (conj (mapv first (reverse before)) (inc choice))))

(defn- ^{:stratum 0} stored?
  "Whether `sink` holds the entry that the receipt in `answer` is for."
  [sink answer]
  (let [receipt (get-in answer [:anomaly/data :audit/receipt] answer)]
    (some #(= receipt (dissoc % :audit/record)) (protocol/read-range sink 1 nil))))

(defn- ^{:stratum 0} miscounted
  "How often `sink` holds each of `records` that it does not hold once."
  [sink records]
  (let [entries (protocol/read-range sink 1 nil)
        times (if (anomaly/anomaly? entries) {} (frequencies (map :audit/record entries)))]
    (for [record records :when (not= 1 (get times record))]
      [record {:stored/times (get times record 0)}])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} append!
  "Append `record` as a caller does: again while nothing was claimed."
  [sink record]
  (loop [tries most-tries]
    (let [answer (protocol/append! sink record)
          unclaimed? (#{:anomalies.agent-environment/ledger-conflict :anomalies.agent-environment/ledger-unavailable}
                      (subtype answer))]
      (if (and unclaimed? (< 1 tries)) (recur (dec tries)) answer))))

(defn ^{:stratum 1} every-order
  "What `(run choose)` returned for every order there is, lazily."
  [run]
  (letfn [(from [choices]
            (let [path (atom [])
                  found (run (fn [options]
                               (let [choice (get choices (count @path) 0)]
                                 (swap! path conj [choice options])
                                 choice)))
                  following (next-path @path)]
              (cons found (lazy-seq (when following (from following))))))]
    (from [])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} problems
  "What is wrong once `records` were appended at once and each caller did
   as its answer says; empty when each record is stored once, in one chain.
   `faults` says how the nth write to the ledger fails: `:write/not-made`,
   `:write/answer-lost` or `:write/late`. `choose` takes the number of
   calls that could be next, and returns the index of one."
  [{:keys [records faults]} choose]
  (let [faults (atom faults)
        late (atom [])
        sink (audit-sink/chained-sink (turns/entries (audit-sink/memory-entries))
                                      (turns/ledger (ledger-store/memory-ledger) faults late)
                                      "orderings")
        answers (turns/at-once! (mapv (fn [record] #(append! sink record)) records) late choose)]
    (reset! faults {})
    (append! sink {:event :began-after-every-answer})
    (run! #(%) @late)
    (let [lost (into {} (remove (comp (partial stored? sink) val)) (zipmap records answers))
          {unknown true untrue false} (group-by (comp #(= :anomalies.audit-sink/append-unknown %) subtype val) lost)]
      (run! #(append! sink (key %)) unknown)
      (into (vec untrue) (miscounted sink records)))))

(comment
  (frequencies (every-order #(problems {:records [{:event :a} {:event :b}] :faults {1 :write/late}} %))))
