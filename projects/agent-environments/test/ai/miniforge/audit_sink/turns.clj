;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.turns
  "Threads that make their store and ledger calls one at a time, in an
   order the caller chooses, while chosen writes to the ledger fail."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.store :as store]
   [ai.miniforge.ledger-store.interface.protocol :as ledger])
  (:import
   (java.util.concurrent LinkedBlockingQueue)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0 :dynamic true} *wait-turn!*
  "Called before each store or ledger call; returns once it may be made."
  (constantly nil))

(def ^{:private true :stratum 0} unavailable
  (anomaly/sub-anomaly :unavailable :anomalies.agent-environment/ledger-unavailable "down" {}))

(defn- ^{:stratum 0} take-turns!
  "Let the `n` threads that `events` reports on make one call at a time, in
   the order `choose` gives, until each has answered. Returns the answers
   by thread. Any of the `late` writes can be made at any turn, or left
   there."
  [^LinkedBlockingQueue events n late choose]
  (loop [waiting (sorted-map) answers {}]
    (if (< (+ (count waiting) (count answers)) n)
      (let [{:keys [id turn answer]} (.take events)]
        (if turn
          (recur (assoc waiting id turn) answers)
          (recur waiting (assoc answers id answer))))
      (let [options (cond-> (into (vec (keys waiting)) @late)
                      (empty? waiting) (conj :turn/none))
            chosen (nth options (choose (count options)))]
        (cond
          (= :turn/none chosen) answers
          (fn? chosen) (do (chosen)
                           (swap! late (partial filterv (complement #{chosen})))
                           (recur waiting answers))
          :else (do (deliver (get waiting chosen) :go)
                    (recur (dissoc waiting chosen) answers)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} entries [inner]
  (reify store/EntryStore
    (entry-text [_ sequence] (*wait-turn!*) (store/entry-text inner sequence))
    (store-new! [_ sequence text] (*wait-turn!*) (store/store-new! inner sequence text))))

(defn ^{:stratum 1} at-once!
  "What each of `fs` returned, called on a thread of its own, in their
   order. See `take-turns!` for `late` and `choose`."
  [fs late choose]
  (let [events (LinkedBlockingQueue.)
        start! (fn [id f]
                 (binding [*wait-turn!* #(let [turn (promise)] (.put events {:id id :turn turn}) @turn)]
                   (future (.put events {:id id :answer (try (f) (catch Throwable t t))}))))]
    (dorun (map-indexed start! fs))
    (let [answers (take-turns! events (count fs) late choose)]
      (run! #(when (instance? Throwable %) (throw %)) (vals answers))
      (mapv answers (range (count fs))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ledger
  "`inner`, whose nth write fails as `faults` says for n. `late` collects
   the writes that were answered as failed and are made afterwards."
  [inner faults late]
  (let [writes (atom 0)]
    (reify ledger/LedgerStore
      (read-entry [_ k] (*wait-turn!*) (ledger/read-entry inner k))
      (write-entry! [_ k revision entry]
        (*wait-turn!*)
        (let [write! #(ledger/write-entry! inner k revision entry)]
          (case (get @faults (swap! writes inc))
            nil (write!)
            :write/not-made unavailable
            :write/answer-lost (do (write!) unavailable)
            :write/late (do (swap! late conj write!) unavailable))))
      (entries [_] (ledger/entries inner)))))
