;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.ledger-store.conformance-fixtures
  "Shared by the conformance fixture's tests: its checks by what they need,
   its outcomes, and targets whose answers are changed."
  (:require
   [ai.miniforge.ledger-store.interface :as sut]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.ledger-store.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} core-checks
  "The checks that need only a store."
  #{:check/unwritten-key-absent :check/writes-read-back :check/stale-write-refused
    :check/revisions-only-grow :check/one-writer-wins})

(def ^{:stratum 0} hook-checks
  "The checks that need a hook."
  #{:check/writes-survive-a-restart :check/cut-off-store-is-unavailable :check/write-refused-to-others})

(defn ^{:stratum 0} outcomes
  "The checks each target from `make-target` gave each outcome."
  [make-target]
  (update-vals (group-by :check/outcome (sut/run-conformance {:make-target make-target}))
               #(set (map :check/id %))))

(defn ^{:stratum 0} refusal
  "What a store answers when it refuses for `reason`."
  [reason]
  (refusal/reason-anomaly reason {}))

(defn ^{:stratum 0} overwrite!
  "Write `entry` under `k` whatever its revision."
  [store k entry]
  (ledger/write-entry! store k (:ledger/revision (ledger/read-entry store k)) entry))

(defn ^{:stratum 0} given-revision
  "An answer that has a revision, with `f` applied to it."
  [f]
  #(cond-> % (:ledger/revision %) (update :ledger/revision f)))

(defn ^{:stratum 0} listing
  "A listing with `f` applied, or the store's refusal."
  [f]
  #(cond-> % (vector? %) f))

(defn ^{:stratum 0} answering
  "`store`, whose calls named in `via` are answered by the function there,
   given the store and the call's arguments."
  [store via]
  (let [call (fn [op f args] (apply (get via op f) store args))]
    (reify ledger/LedgerStore
      (read-entry [_ k] (call :read ledger/read-entry [k]))
      (write-entry! [_ k revision entry] (call :write ledger/write-entry! [k revision entry]))
      (entries [_] (call :entries ledger/entries [])))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} by-thread-write
  "A write that takes any revision from a thread other than the first to
   name it under that key. Each racing writer has a thread of its own, and
   the other checks use one for all their writes."
  []
  (let [first-to-name (atom {})]
    (fn [store k revision entry]
      (locking first-to-name
        (let [me (Thread/currentThread)
              named [k revision]]
          (if (= me (get (swap! first-to-name #(merge {named me} %)) named))
            (ledger/write-entry! store k revision entry)
            (overwrite! store k entry)))))))

(defn ^{:stratum 1} renumbered
  "Answers whose revisions are changed by `out`, and the revisions they are
   given by `in`."
  [out in]
  {:write (fn [store k revision entry]
            ((given-revision out) (ledger/write-entry! store k (some-> revision in) entry)))
   :read (comp (given-revision out) ledger/read-entry)
   :entries (comp (listing (partial mapv (given-revision out))) ledger/entries)})

(defn ^{:stratum 1} target
  "A target over a store in memory, which its hooks treat as storage, whose
   answers `via` changes."
  [via]
  (let [storage (sut/memory-ledger)
        down? (atom false)
        refuse-when-down (fn [f] #(if @down? (refusal :anomalies.agent-environment/ledger-unavailable) (apply f %&)))
        reachable (answering storage {:read (refuse-when-down ledger/read-entry)
                                      :write (refuse-when-down ledger/write-entry!)
                                      :entries (refuse-when-down ledger/entries)})
        store (answering reachable via)]
    {:store store
     :reopen (constantly store)
     :disconnect! #(reset! down? true)
     :write-as-other! (constantly sut/write-refused)}))
