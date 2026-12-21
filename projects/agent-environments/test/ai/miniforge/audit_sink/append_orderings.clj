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

(def ^{:private true :stratum 0} recovery-record
  "What is appended once every caller has its answer. Its append begins
   after each of them, as `append-unknown` asks."
  {:event :began-after-every-answer})

(defn- ^{:stratum 0} stored?
  "Whether `sink` holds `record` in the entry that the receipt in `answer`
   names."
  [sink record answer]
  (let [receipt (get-in answer [:anomaly/data :audit/receipt] answer)]
    (boolean (some #{(assoc receipt :audit/record record)} (protocol/read-range sink 1 nil)))))

(defn- ^{:stratum 0} miscounted
  "How often `sink` holds each of `records` that it does not hold once."
  [sink records]
  (let [entries (protocol/read-range sink 1 nil)
        times (if (anomaly/anomaly? entries) {} (frequencies (map :audit/record entries)))]
    (for [record records :when (not= 1 (get times record))]
      [record {:stored/times (get times record 0)}])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} to-append-again?
  "Whether `answer` sends its caller to look for the entry it names, and to
   append again when that is not there."
  [answer]
  (and (= :anomalies.audit-sink/append-unknown (subtype answer))
       (every? #(get-in answer [:anomaly/data :audit/receipt %]) [:audit/sequence :audit/digest])))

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
   A receipt must name its record's entry as soon as it is given. One in an
   anomaly must after the next append, which may be what stores it, unless
   it sends the caller to append again.
   `faults` says how the nth write to the ledger fails: `:write/not-made`,
   `:write/answer-lost` or `:write/late`. `choose` takes the number of
   calls that could be next, and returns the index of one."
  [{:keys [records faults]} choose]
  (let [faults (atom faults)
        late (atom [])
        entries (audit-sink/memory-entries)
        ledger (ledger-store/memory-ledger)
        ;; It takes no turns, so reading what is stored adds no orders.
        reader (audit-sink/chained-sink entries ledger "orderings")
        sink (audit-sink/chained-sink (turns/entries entries) (turns/ledger ledger faults late) "orderings")
        appended (fn [record]
                   (let [answer (append! sink record)]
                     {:record record
                      :answer answer
                      :receipt-true? (and (nil? (subtype answer)) (stored? reader record answer))}))
        appended-at-once (fn [records] (turns/at-once! (mapv (fn [record] #(appended record)) records) late choose))
        answers (appended-at-once records)
        _ (reset! faults {})
        recovery (appended-at-once [recovery-record])
        _ (run! #(%) @late)
        as-answered? (fn [{:keys [record answer receipt-true?]}]
                       (or receipt-true? (and (subtype answer) (stored? reader record answer))))
        {again true untrue false} (group-by (comp to-append-again? :answer) (remove as-answered? answers))
        retried (mapv (comp appended :record) again)]
    (into (vec untrue)
          cat
          [(remove :receipt-true? (concat recovery retried))
           (miscounted reader (conj (vec records) recovery-record))])))

(comment
  (frequencies (every-order #(problems {:records [{:event :a} {:event :b}] :faults {1 :write/late}} %))))
