;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.interface-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.checkpoint :as checkpoint]
   [ai.miniforge.audit-sink.entry :as entry]
   [ai.miniforge.audit-sink.interface :as sut]
   [ai.miniforge.audit-sink.interface.protocol :as audit]
   [ai.miniforge.audit-sink.sink :as sink]
   [ai.miniforge.audit-sink.store :as entry-store]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} three
  [{:event/n 1} {:event/n 2} {:event/n 3}])

(def ^{:stratum 0 :private true} sink-id
  "The id of a sink a test builds over its own stores."
  "s")

(def ^{:stratum 0 :private true} overflowing-depth
  "How deeply a stored text nests vectors to overflow the EDN reader's stack."
  200000)

(def ^{:stratum 0 :private true} lone-surrogate
  "A string UTF-8 cannot carry: it writes as `?`."
  (str (char 0xD800)))

(def ^{:stratum 0 :private true} racing-appends
  "How many appends race on one sink."
  40)

(def ^{:stratum 0 :private true} ledger-down
  (anomaly/anomaly :unavailable "ledger down" {}))

(defn- ^{:stratum 0} texts
  "The memory entry store's texts under `sink`."
  [sink]
  (get-in sink [:entries :texts]))

(defn- ^{:stratum 0} fault
  "`[sequence fault]` of a chain-broken anomaly, or its subtype otherwise."
  [answer]
  (if (= :anomalies.audit-sink/chain-broken (anomaly/subtype answer))
    ((juxt :audit/sequence :chain/fault) (:anomaly/data answer))
    (anomaly/subtype answer)))

(defn- ^{:stratum 0} sink-of
  "A memory sink holding `records`, appended in order."
  [records]
  (let [sink (sut/memory-sink)]
    (run! #(audit/append! sink %) records)
    sink))

(deftest ^{:stratum 0} the-repl-printer-binding-changes-nothing-test
  (testing "given an append with namespace maps printed → it reads back with them off"
    (let [sink (sut/memory-sink)]
      (binding [*print-namespace-maps* true]
        (audit/append! sink {:event/n 1 :event/kind :start}))
      (audit/append! sink {:event/n 2})
      (is (= [1 2] (mapv (comp :event/n :audit/record) (audit/read-range sink 1 nil)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} failing-claim
  "A ledger over `store` whose first `failing` writes each run `before`
   with their arguments, then fail with `ledger-down`. With `blind?` the
   read after a failure fails too."
  [store before failing blind?]
  (let [writes (atom 0)
        blind (atom false)]
    (reify ledger/LedgerStore
      (read-entry [_ k]
        (if (compare-and-set! blind true false) ledger-down (ledger/read-entry store k)))
      (write-entry! [_ k revision entry]
        (if (<= (swap! writes inc) failing)
          (do (before k revision entry) (reset! blind blind?) ledger-down)
          (ledger/write-entry! store k revision entry)))
      (entries [_] (ledger/entries store)))))

(def ^{:stratum 1 :private true} overflowing-text
  "A stored text nested `overflowing-depth` deep."
  (str (str/join (repeat overflowing-depth "[")) (str/join (repeat overflowing-depth "]"))))

(def ^{:stratum 1 :private true} overflowing-record
  "A record nested `overflowing-depth` deep."
  {:event/nest (nth (iterate vector []) overflowing-depth)})

(defn- ^{:stratum 1} race-appends!
  "The answers of `racing-appends` appends to `sink` started at once."
  [sink]
  (->> (range racing-appends)
       (mapv (fn [n] (future (audit/append! sink {:event/n n}))))
       (mapv deref)))

(deftest ^{:stratum 1} append-and-read-test
  (testing "given three appends → receipts number them from 1 and reads return them in ranges"
    (let [sink (sut/memory-sink)
          receipts (mapv #(audit/append! sink %) three)]
      (is (= [1 2 3] (mapv :audit/sequence receipts)))
      (is (= three (mapv :audit/record (audit/read-range sink 1 nil))))
      (is (= receipts (mapv #(dissoc % :audit/record) (audit/read-range sink 1 nil))))
      (is (= [{:event/n 2}] (mapv :audit/record (audit/read-range sink 2 3))))
      (is (= [] (audit/read-range sink 2 2)))
      (is (= [] (audit/read-range (sut/memory-sink) 1 nil))))))

(deftest ^{:stratum 1} invalid-ranges-are-refused-test
  (testing "given a start below 1, an end before it or not an integer → the range is refused"
    (doseq [[start end] [[0 nil] [nil nil] [3 2] [1 "2"]]]
      (is (= :anomalies.audit-sink/invalid-range
             (fault (audit/read-range (sut/memory-sink) start end)))))))

(deftest ^{:stratum 1} an-entry-stored-without-the-checkpoint-stops-appends-test
  (testing "given an entry stored past the checkpoint → appends fail and reads still pass"
    (let [sink (sink-of three)]
      (swap! (texts sink) assoc 4 (entry/encode 4 nil {:forged true}))
      (is (= [4 :chain/unclaimed] (fault (audit/append! sink {:event/n 4}))))
      (is (= [4 :chain/unclaimed] (fault (audit/append! sink {:event/n 5}))))
      (is (= three (mapv :audit/record (audit/read-range sink 1 nil))))))
  (testing "given an entry stored past the checkpoint holding the record appended next → the append still fails"
    (let [sink (sink-of three)
          previous (:audit/digest (last (audit/read-range sink 1 nil)))]
      (swap! (texts sink) assoc 4 (entry/encode 4 previous {:event/n 4}))
      (is (= [4 :chain/unclaimed] (fault (audit/append! sink {:event/n 4})))))))

(deftest ^{:stratum 1} an-append-that-finds-the-next-entry-stored-starts-again-test
  (testing "given another append storing the next entry after this one read the checkpoint → this one is stored after it"
    (let [entries (sut/memory-entries)
          store (ledger-store/memory-ledger)
          other (sut/chained-sink entries store sink-id)
          raced? (atom false)
          racing (reify entry-store/EntryStore
                   (entry-text [_ sequence]
                     (when (compare-and-set! raced? false true)
                       (audit/append! other {:event/n 1}))
                     (entry-store/entry-text entries sequence))
                   (store-new! [_ sequence text]
                     (entry-store/store-new! entries sequence text)))
          sink (sut/chained-sink racing store sink-id)]
      (is (= 2 (:audit/sequence (audit/append! sink {:event/n 2}))))
      (is (= [1 2] (mapv (comp :event/n :audit/record) (audit/read-range sink 1 nil)))))))

(deftest ^{:stratum 1} an-entry-stored-after-the-claim-stops-the-append-test
  (testing "given an entry stored without a claim between this append's claim and its store → the append fails and it stays"
    (let [entries (sut/memory-entries)
          forged (entry/encode 1 nil {:forged true})
          forging (reify entry-store/EntryStore
                    (entry-text [_ sequence] (entry-store/entry-text entries sequence))
                    (store-new! [_ sequence text]
                      (entry-store/store-new! entries sequence forged)
                      (entry-store/store-new! entries sequence text)))
          sink (sut/chained-sink forging (ledger-store/memory-ledger) sink-id)]
      (is (= [1 :chain/unclaimed] (fault (audit/append! sink {:event/n 1}))))
      (is (= forged (entry-store/entry-text entries 1))))))

(deftest ^{:stratum 1} an-entry-store-that-cannot-answer-stops-the-append-test
  (testing "given an entry store whose reads fail → the append returns its anomaly"
    (let [down (anomaly/anomaly :unavailable "entry store down" {})
          failing (reify entry-store/EntryStore
                    (entry-text [_ _] down)
                    (store-new! [_ _ _] true))
          sink (sut/chained-sink failing (ledger-store/memory-ledger) sink-id)]
      (is (= down (audit/append! sink {:event/n 1}))))))

(deftest ^{:stratum 1} a-ledger-that-fails-the-second-read-stops-the-append-test
  (testing "given an entry stored past an absent checkpoint and a ledger whose next read fails → the append returns the ledger's anomaly"
    (let [down (anomaly/anomaly :unavailable "ledger down" {})
          store (ledger-store/memory-ledger)
          reads (atom 0)
          failing (reify ledger/LedgerStore
                    (read-entry [_ k] (if (= 1 (swap! reads inc)) (ledger/read-entry store k) down))
                    (write-entry! [_ k revision entry] (ledger/write-entry! store k revision entry))
                    (entries [_] (ledger/entries store)))
          sink (sut/chained-sink (sut/memory-entries) failing sink-id)]
      (swap! (texts sink) assoc 1 (entry/encode 1 nil {:forged true}))
      (is (= down (audit/append! sink {:event/n 1}))))))

(deftest ^{:stratum 1} a-pending-entry-is-stored-by-the-next-append-test
  (testing "given an append that stopped after naming its entry → the next append stores it"
    (let [entries (sut/memory-entries)
          store (ledger-store/memory-ledger)
          sink (sut/chained-sink entries store sink-id)
          k (sink/ledger-key sink-id)
          _ (audit/append! sink {:event/n 1})
          {:ledger/keys [entry revision]} (ledger/read-entry store k)]
      (ledger/write-entry! store k revision (checkpoint/with-pending entry {:event/n 2} (random-uuid)))
      (is (= [{:event/n 1}] (mapv :audit/record (audit/read-range sink 1 nil))))
      (is (= 3 (:audit/sequence (audit/append! sink {:event/n 3}))))
      (is (= [1 2 3] (mapv (comp :event/n :audit/record)
                           (audit/read-range (sut/chained-sink entries store sink-id) 1 nil)))))))

(deftest ^{:stratum 1} a-failure-after-the-claim-leaves-the-append-pending-test
  (let [first-receipt (entry/text-receipt (entry/encode 1 nil {:event/n 1}))
        down (anomaly/anomaly :unavailable "down" {})
        read-back (fn [entries store]
                    (mapv (comp :event/n :audit/record)
                          (audit/read-range (sut/chained-sink entries store sink-id) 1 nil)))]
    (testing "given an entry store whose first write fails → append-pending with the claimed receipt and the failure; the next append stores it first, and each record is read back once"
      (let [entries (sut/memory-entries)
            store (ledger-store/memory-ledger)
            writes (atom 0)
            failing (reify entry-store/EntryStore
                      (entry-text [_ sequence] (entry-store/entry-text entries sequence))
                      (store-new! [_ sequence text]
                        (if (= 1 (swap! writes inc)) down (entry-store/store-new! entries sequence text))))
            sink (sut/chained-sink failing store sink-id)
            pending (audit/append! sink {:event/n 1})]
        (is (= :anomalies.audit-sink/append-pending (anomaly/subtype pending)))
        (is (= :unavailable (:anomaly/type pending)) "not the conflict the protocol says to retry")
        (is (= {:audit/receipt first-receipt :audit/cause down} (:anomaly/data pending)))
        (is (= 2 (:audit/sequence (audit/append! sink {:event/n 2}))))
        (is (= [1 2] (read-back entries store)))))
    (testing "given a ledger whose write after the store fails → append-pending; the next append finds the entry stored and moves on"
      (let [entries (sut/memory-entries)
            store (ledger-store/memory-ledger)
            writes (atom 0)
            failing (reify ledger/LedgerStore
                      (read-entry [_ k] (ledger/read-entry store k))
                      (write-entry! [_ k revision entry]
                        (if (= 2 (swap! writes inc)) down (ledger/write-entry! store k revision entry)))
                      (entries [_] (ledger/entries store)))
            sink (sut/chained-sink entries failing sink-id)
            pending (audit/append! sink {:event/n 1})]
        (is (= {:audit/receipt first-receipt :audit/cause down} (:anomaly/data pending)))
        (is (= 2 (:audit/sequence (audit/append! sink {:event/n 2}))))
        (is (= [1 2] (read-back entries store)))))))

(deftest ^{:stratum 1} a-claim-that-lost-a-race-is-not-read-back-test
  (testing "given a claim write that lost a race and a ledger that cannot be read again → the conflict, to retry"
    (let [lost (anomaly/sub-anomaly :conflict :anomalies.agent-environment/ledger-conflict "lost" {})
          store (ledger-store/memory-ledger)
          reads (atom 0)
          racing (reify ledger/LedgerStore
                   (read-entry [_ k] (if (= 1 (swap! reads inc)) (ledger/read-entry store k) ledger-down))
                   (write-entry! [_ _ _ _] lost)
                   (entries [_] (ledger/entries store)))]
      (is (= lost (audit/append! (sut/chained-sink (sut/memory-entries) racing sink-id) {:event/n 1}))))))

(deftest ^{:stratum 1} a-checkpoint-no-sink-writes-is-refused-test
  (testing "given a checkpoint of the wrong shape → reads and appends refuse it"
    (doseq [checkpoint ["x" '(1) {:audit/sequence "3" :audit/digest "d"} {:audit/pending 7}
                        {:audit/sequence nil :audit/digest nil} {:audit/pending nil}]]
      (let [store (ledger-store/memory-ledger)
            sink (sut/chained-sink (sut/memory-entries) store sink-id)]
        (ledger/write-entry! store (sink/ledger-key sink-id) nil checkpoint)
        (is (= :anomalies.audit-sink/checkpoint-unreadable (fault (audit/read-range sink 1 nil)))
            (pr-str checkpoint))
        (is (= :anomalies.audit-sink/checkpoint-unreadable (fault (audit/append! sink {:event/n 1})))
            (pr-str checkpoint))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-failed-claim-write-is-read-back-test
  (let [claimed (entry/text-receipt (entry/encode 1 nil {:event/n 1}))
        publish (fn [store _ k revision entry] (ledger/write-entry! store k revision entry))
        skip (constantly nil)
        settle-it (fn [store other & args]
                    (apply publish store other args)
                    (audit/append! other {:event/n 2}))
        take-it (fn [_ other & _] (audit/append! other {:event/n 2}))
        claim-same (fn [store _ k revision _]
                     (ledger/write-entry! store k revision
                                          (checkpoint/with-pending (:ledger/entry (ledger/read-entry store k))
                                                                   {:event/n 1} (random-uuid))))
        link-same (fn [store other & args]
                    (apply claim-same store other args)
                    (entry-store/store-new! (:entries other) 1 (:audit/pending (last args))))
        unknown {:anomaly/type :unavailable
                 :anomaly/subtype :anomalies.audit-sink/append-unknown
                 :anomaly/data {:audit/receipt claimed :audit/cause ledger-down}}]
    (doseq [[given before failing blind? store-blind? expected read-back]
            [["written, then failed → written again and settled" publish 1 false false claimed [1 3]]
             ["written, then failed twice → append-unknown" publish 2 false false unknown [1 3]]
             ["not written → the failure, to retry" skip 1 false false ledger-down [3]]
             ["written, then settled by another append → append-unknown" settle-it 1 false false unknown [1 2 3]]
             ["not written while another append claimed the same record → the failure" claim-same 1 false false ledger-down [1 3]]
             ["not written while another append claimed and linked the same record → append-unknown" link-same 1 false false unknown [1 3]]
             ["not written while another append took its sequence → the failure" take-it 1 false false ledger-down [2 3]]
             ["written, then not readable → append-unknown" publish 1 true false unknown [1 3]]
             ["not written, the sequence taken and its entry not readable → append-unknown" take-it 1 false true unknown [2 3]]]]
      (testing (str "given a claim write " given ", and the record appended next is stored once")
        (let [entries (sut/memory-entries)
              store-blind (atom false)
              seen (reify entry-store/EntryStore
                     (entry-text [_ sequence]
                       (if (compare-and-set! store-blind true false) ledger-down (entry-store/entry-text entries sequence)))
                     (store-new! [_ sequence text] (entry-store/store-new! entries sequence text)))
              store (ledger-store/memory-ledger)
              other (sut/chained-sink entries store sink-id)
              before! (fn [& args]
                        (apply before store other args)
                        (reset! store-blind store-blind?))
              sink (sut/chained-sink seen (failing-claim store before! failing blind?) sink-id)
              answer (audit/append! sink {:event/n 1})]
          (is (= expected (if (anomaly/subtype answer)
                            (select-keys answer [:anomaly/type :anomaly/subtype :anomaly/data])
                            answer)))
          (when-not (anomaly/anomaly? answer)
            (is (= [answer] (mapv #(select-keys % [:audit/sequence :audit/digest]) (audit/read-range sink 1 nil)))
                "a receipt names an entry readable at once"))
          (is (= (count read-back) (:audit/sequence (audit/append! sink {:event/n 3}))))
          (is (= read-back (mapv (comp :event/n :audit/record) (audit/read-range sink 1 nil)))))))))

(deftest ^{:stratum 2} a-claim-read-back-whose-entry-cannot-be-stored-is-pending-test
  (testing "given a claim written, then failed, and its entry not storable → append-pending; the next append stores it first"
    (let [entries (sut/memory-entries)
          store (ledger-store/memory-ledger)
          down? (atom true)
          failing (reify entry-store/EntryStore
                    (entry-text [_ sequence] (entry-store/entry-text entries sequence))
                    (store-new! [_ sequence text]
                      (if (compare-and-set! down? true false)
                        (anomaly/anomaly :unavailable "entry store down" {})
                        (entry-store/store-new! entries sequence text))))
          sink (sut/chained-sink failing (failing-claim store (partial ledger/write-entry! store) 1 false) sink-id)]
      (is (= :anomalies.audit-sink/append-pending (anomaly/subtype (audit/append! sink {:event/n 1}))))
      (is (= 2 (:audit/sequence (audit/append! sink {:event/n 3}))))
      (is (= [1 3] (mapv (comp :event/n :audit/record) (audit/read-range sink 1 nil)))))))

(deftest ^{:stratum 2} records-must-read-back-equal-test
  (testing "given an Instant, a Date, a non-map, keys that write as one instant, text UTF-8 cannot carry or a deep nesting → only the Instant is kept"
    (let [sink (sut/memory-sink)
          at (Instant/parse "2026-12-10T01:02:03.123456789Z")]
      (is (= 1 (:audit/sequence (audit/append! sink {:at at}))))
      (is (= [{:at at}] (mapv :audit/record (audit/read-range sink 1 nil))))
      (doseq [record [{:at (Date.)} [1 2] nil {:f (Object.)}
                      {(Date. 0) :date (Instant/ofEpochMilli 0) :instant}
                      {:event/note lone-surrogate} overflowing-record]]
        (is (= :anomalies.audit-sink/invalid-record (fault (audit/append! sink record))))))))

(deftest ^{:stratum 2} tampering-shows-on-read-test
  (let [forged-2 (entry/encode 2 (:audit/digest (first (audit/read-range (sink-of three) 1 2)))
                               {:event/n 20})]
    (doseq [[label tamper want] [["rewritten middle" #(assoc % 2 forged-2) [3 :chain/unlinked]]
                                 ["unreadable middle" #(assoc % 2 "{:x") [2 :chain/unreadable]]
                                 ["reformatted middle" #(update % 2 str " ") [2 :chain/unreadable]]
                                 ["rewritten last" #(assoc % 3 (entry/encode 3 nil {})) [3 :chain/unlinked]]
                                 ["deleted newest" #(dissoc % 3) [3 :chain/missing]]
                                 ["deleted middle" #(dissoc % 2) [2 :chain/missing]]
                                 ["moved" #(assoc % 2 (get % 3)) [2 :chain/misplaced]]
                                 ["deeply nested" #(assoc % 2 overflowing-text) [2 :chain/unreadable]]]]
      (testing (str "given a " label " entry → the read names where the chain breaks")
        (let [sink (sink-of three)]
          (swap! (texts sink) tamper)
          (is (= want (fault (audit/read-range sink 1 nil))))))))
  (testing "given a stored ? swapped for a lone surrogate, which hashes the same → the read refuses the entry"
    (let [sink (sink-of [{:event/n 1} {:event/note "?"} {:event/n 3}])]
      (swap! (texts sink) update 2 str/replace "?" lone-surrogate)
      (is (= [2 :chain/unreadable] (fault (audit/read-range sink 1 nil))))))
  (testing "given a rewritten last entry that still links → the read fails against the checkpoint"
    (let [sink (sink-of three)
          previous (:audit/digest (second (audit/read-range sink 1 nil)))]
      (swap! (texts sink) assoc 3 (entry/encode 3 previous {:event/n 30}))
      (is (= [3 :chain/checkpoint-mismatch] (fault (audit/read-range sink 1 nil)))))))

(deftest ^{:stratum 2} racing-appends-keep-one-chain-test
  (testing "given appends racing on one sink → each is stored once or loses with a ledger conflict"
    (let [sink (sut/memory-sink)
          answers (race-appends! sink)
          stored (remove anomaly/anomaly? answers)]
      (is (every? #(= :anomalies.agent-environment/ledger-conflict (anomaly/subtype %))
                  (filter anomaly/anomaly? answers)))
      (is (= (sort (map :audit/sequence stored))
             (range 1 (inc (count stored)))))
      (is (= (count stored) (count (audit/read-range sink 1 nil)))))))
