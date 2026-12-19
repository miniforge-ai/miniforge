;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.ledger-store.conformance
  "The checks every ledger store must pass (hosting-target contract, need
   3): the three guarantees in `interface.protocol`, and refusal of other
   identities. Each check uses keys of its own, so a target's storage may
   hold other entries."
  (:require
   [ai.miniforge.conformance.interface :as conformance]
   [ai.miniforge.ledger-store.conformance.trial :as t]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} unwritten-absent
  "An unwritten key reads as absent, is not listed, and takes no write
   naming a revision. It is read before that write too, the first a target
   is given, as well as after."
  [{:keys [store]}]
  (let [k (t/new-key)
        look (fn [] {:absent? (= ledger/absent (ledger/read-entry store k))
                     :unlisted? (= {} (t/rows store [k]))})
        before (look)
        outcome (t/outcome (ledger/write-entry! store k 1 (t/entry 1)))
        after (look)]
    [(and (= {:absent? true :unlisted? true} before after) (= :conflict outcome))
     {:before before :write-naming-a-revision outcome :after after}]))

(defn ^{:stratum 0} read-back
  "Two keys' newest entries read back equal at the revisions their writes
   returned, and are listed once each."
  [{:keys [store]}]
  (let [ks [(t/new-key) (t/new-key)]
        written (into {} (map (fn [k]
                                (let [entries [(t/entry 1) (t/entry 2)]]
                                  [k {:ledger/entry (peek entries)
                                      :ledger/revision (last (t/write-all! store k entries))}])))
                      ks)
        detail {:read? (= written (into {} (map (juxt identity (partial ledger/read-entry store))) ks))
                :listed? (= written (t/rows store ks))}]
    [(every? true? (vals detail)) detail]))

(defn ^{:stratum 0} stale-refused
  "A write that names any revision but the key's own is a conflict and
   changes nothing, though the key holds the same entry it held at an
   earlier one."
  [{:keys [store]}]
  (let [k (t/new-key)
        [a b] [(t/entry 1) (t/entry 2)]
        [one two three] (t/write-all! store k [a b a])
        outcomes (mapv #(t/outcome (ledger/write-entry! store k % b)) [nil one two ((fnil inc 0) three)])
        kept? (= {:ledger/entry a :ledger/revision three} (ledger/read-entry store k))]
    [(and kept? (= (repeat 4 :conflict) outcomes)) {:outcomes outcomes :kept? kept?}]))

(defn ^{:stratum 0} revisions-grow
  "Each write of a key is given a later revision, the same entry again
   included."
  [{:keys [store]}]
  (let [[a b] [(t/entry 1) (t/entry 2)]
        revisions (t/write-all! store (t/new-key) [a a b a])
        grow? (and (every? integer? revisions) (apply < revisions))]
    [grow? {:revisions (vec revisions)}]))

(defn ^{:stratum 0} one-writer-wins
  "Of many writers naming one revision at once, one writes and the rest
   conflict: for a key's first write, then for its second. Half of them
   write through a reopened store when the target can open one. Nothing
   more is asked of a store whose race went wrong: it may not answer."
  [{:keys [store reopen]}]
  (let [stores (cond-> [store] reopen (conj (reopen)))
        k (t/new-key)
        contest (fn [revision]
                  (let [answers (t/race stores k revision)
                        [[entry answer]] (filter (comp #{:written} t/outcome peek) answers)
                        outcomes (frequencies (map (comp t/outcome peek) answers))]
                    {:outcomes outcomes
                     :revision (:ledger/revision answer)
                     :won? (and (= {:written 1 :conflict (dec t/writers)} outcomes)
                                (every? #(= {:ledger/entry entry :ledger/revision (:ledger/revision answer)}
                                            (ledger/read-entry % k))
                                        stores))}))
        first-race (contest nil)
        races (cond-> [first-race] (:won? first-race) (conj (contest (:revision first-race))))]
    [(every? :won? races)
     {:races (mapv #(dissoc % :revision) races)}]))

(defn ^{:stratum 0} survives-restart
  "What was acknowledged is there, at its revision, in a store opened after
   a restart, which takes the next write and gives it a later revision. That
   write is there in turn, in the original, restarted and newly opened stores. Nil
   when the target has no `reopen`."
  [{:keys [store reopen]}]
  (when reopen
    (let [k (t/new-key)
          [a b c] (map t/entry [1 2 3])
          [one two] (t/write-all! store k [a b])
          restarted (reopen)
          read (ledger/read-entry restarted k)
          listed (t/rows restarted [k])
          stale (t/outcome (ledger/write-entry! restarted k one c))
          answer (ledger/write-entry! restarted k two c)
          newest {:ledger/entry c :ledger/revision (:ledger/revision answer)}
          kept {:ledger/entry b :ledger/revision two}
          detail {:read? (= kept read) :listed? (= {k kept} listed)
                  :stale stale
                  :later? (and (= :written (t/outcome answer)) (< two (:ledger/revision answer)))
                  :kept? (every? #(= newest (ledger/read-entry % k) (get (t/rows % [k]) k)) [store restarted (reopen)])}]
      [(= {:read? true :listed? true :stale :conflict :later? true :kept? true} detail) detail])))

(defn ^{:stratum 0} cut-off-unavailable
  "A store that cannot reach its storage says so, one opened since
   included: a written key never reads as absent, nor a listing as empty.
   Nil when the target has no `disconnect!`."
  [{:keys [store reopen disconnect!]}]
  (when disconnect!
    (let [k (t/new-key)
          [revision] (t/write-all! store k [(t/entry 1)])
          _ (disconnect!)
          stores (cond-> [store] reopen (conj (reopen)))
          outcomes (mapv (fn [s] (mapv t/outcome [(ledger/read-entry s k)
                                                  (ledger/write-entry! s k revision (t/entry 2))
                                                  (ledger/entries s)]))
                         stores)]
      [(and (integer? revision) (every? #{[:unavailable :unavailable :unavailable]} outcomes))
       {:outcomes outcomes}])))

(defn ^{:stratum 0} others-refused
  "Another identity can neither change an entry nor create one. Nil when
   the target has no `write-as-other!`."
  [{:keys [store write-as-other!]}]
  (when write-as-other!
    (let [[k unwritten] (repeatedly t/new-key)
          entry (t/entry 1)
          [revision] (t/write-all! store k [entry])
          detail {:change-refused? (= t/refused (write-as-other! k revision (t/entry 2)))
                  :kept? (= {:ledger/entry entry :ledger/revision revision} (ledger/read-entry store k))
                  :creation-refused? (= t/refused (write-as-other! unwritten nil (t/entry 2)))
                  :absent? (= ledger/absent (ledger/read-entry store unwritten))}]
      [(every? true? (vals detail)) detail])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run
  [{:keys [make-target]}]
  (conformance/run [[:check/unwritten-key-absent unwritten-absent]
                    [:check/writes-read-back read-back]
                    [:check/stale-write-refused stale-refused]
                    [:check/revisions-only-grow revisions-grow]
                    [:check/one-writer-wins one-writer-wins]
                    [:check/writes-survive-a-restart survives-restart]
                    [:check/cut-off-store-is-unavailable cut-off-unavailable]
                    [:check/write-refused-to-others others-refused]]
                   make-target))

(comment
  (run {:make-target (constantly {})}))
