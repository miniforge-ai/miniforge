;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.ledger-store.broken-ledgers-test
  "Each way a store can break the port's promises fails the checks that
   cover it, and no others."
  (:require
   [ai.miniforge.ledger-store.conformance.trial :as trial]
   [ai.miniforge.ledger-store.conformance-fixtures :refer [answering by-thread-write core-checks given-revision hook-checks listing outcomes overwrite! refusal renumbered target]]
   [ai.miniforge.ledger-store.interface :as sut]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.util.concurrent CountDownLatch TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} instants-as-text [answer]
  (cond-> answer
    (:ledger/entry answer) (update :ledger/entry update-vals #(if (inst? %) (str %) %))))

(defn- ^{:stratum 0} others-write
  "Changes a target to make another identity's write when `makes?` accepts
   the revision it names, and to answer `(says answer)` for it."
  [makes? says]
  (fn [{:keys [store] :as t}]
    (assoc t :write-as-other! (fn [k revision entry]
                                (if (makes? revision)
                                  (says (ledger/write-entry! store k revision entry))
                                  sut/write-refused)))))

(defn- ^{:stratum 0} taking-also
  "A write that also takes a revision `also?` accepts, given it and the
   revision of a key that has one."
  [also?]
  (fn [store k revision entry]
    (let [current (:ledger/revision (ledger/read-entry store k))]
      (if (and current (also? revision current))
        (overwrite! store k entry)
        (ledger/write-entry! store k revision entry)))))

(defn- ^{:stratum 0} write-by-content
  "A write that also takes an old revision whose entry the key holds
   again. `history` keeps each revision's entry."
  [history]
  (fn [store k revision entry]
    (locking history
      (let [then (get @history [k revision])
            back? (and (some? then) (= then (:ledger/entry (ledger/read-entry store k))))
            answer (if back? (overwrite! store k entry) (ledger/write-entry! store k revision entry))]
        (swap! history assoc [k (:ledger/revision answer)] entry)
        answer))))

(deftest ^{:stratum 0} a-race-that-does-not-end-fails-in-time-test
  (testing "given a store that never answers two writers at once → that check fails, the others run, its writers are stopped, and it gets no second race"
    (let [runner (Thread/currentThread)
          stopped (atom 0)
          [all-writing all-stopped] (repeatedly #(CountDownLatch. trial/writers))
          answers-in-time trial/answers-in-time
          write (fn [store k revision entry]
                  (if (= runner (Thread/currentThread))
                    (ledger/write-entry! store k revision entry)
                    (try (.countDown all-writing)
                         @(promise) (finally (swap! stopped inc) (.countDown all-stopped)))))]
      (with-redefs [trial/race-timeout-ms 20
                    trial/answers-in-time (fn [contests]
                                            (is (.await all-writing 10 TimeUnit/SECONDS) "its time starts once every writer writes")
                                            (answers-in-time contests))]
        (is (= #{:check/one-writer-wins} (:check/failed (outcomes #(target {:write write}))))))
      (is (.await all-stopped 10 TimeUnit/SECONDS))
      (is (= trial/writers @stopped)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} broken-targets
  "Targets changed in some other way: what is wrong, the change, and the
   checks it must fail."
  [["forgets at a restart"
    #(assoc % :reopen sut/memory-ledger)
    #{:check/one-writer-wins :check/writes-survive-a-restart :check/cut-off-store-is-unavailable}]
   ["does not answer a third write after a restart"
    (fn [{:keys [store] :as t}]
      (assoc t :reopen #(answering store {:write (fn [s k revision entry]
                                                   (if (= 2 revision) {} (ledger/write-entry! s k revision entry)))})))
    #{:check/writes-survive-a-restart}]
   ["lists a key at an earlier revision after a restart, until its next write"
    (fn [{:keys [store] :as t}]
      (let [written? (atom false)]
        (assoc t :reopen #(answering store {:write (fn [& args] (reset! written? true) (apply ledger/write-entry! args))
                                            :entries (comp (listing (partial mapv (fn [row] (cond-> row (not @written?) (assoc :ledger/revision 1)))))
                                                           ledger/entries)}))))
    #{:check/writes-survive-a-restart}]
   ["is never reachable"
    (fn [{:keys [disconnect!] :as t}] (disconnect!) t)
    (into core-checks hook-checks)]
   ["acknowledges a third write after a restart, and does not store it"
    (fn [{:keys [store] :as t}]
      (assoc t :reopen #(answering store {:write (fn [s k revision entry]
                                                   (if (= 2 revision) {:ledger/revision 3} (ledger/write-entry! s k revision entry)))})))
    #{:check/writes-survive-a-restart}]
   ["keeps a third write after a restart to the store that took it"
    (fn [{:keys [store] :as t}]
      (assoc t :reopen (fn []
                         (let [own (atom nil)]
                           (answering store {:write (fn [s k revision entry]
                                                      (if (= 2 revision)
                                                        (reset! own {:ledger/entry entry :ledger/revision 3})
                                                        (ledger/write-entry! s k revision entry)))
                                             :read (fn [s k] (or @own (ledger/read-entry s k)))
                                             :entries (comp (listing (partial mapv #(merge % @own))) ledger/entries)})))))
    #{:check/writes-survive-a-restart}]
   ["starts its revisions again at a restart"
    (fn [{:keys [store] :as t}]
      (assoc t :reopen #(answering store {:write (fn [s k revision entry]
                                                   (cond-> (ledger/write-entry! s k revision entry)
                                                     (= 2 revision) (assoc :ledger/revision 1)))})))
    #{:check/writes-survive-a-restart}]
   ["lets another identity change an entry"
    (others-write some? identity)
    #{:check/write-refused-to-others}]
   ["lets another identity create an entry"
    (others-write nil? identity)
    #{:check/write-refused-to-others}]
   ["says it refused a change it made"
    (others-write some? (constantly sut/write-refused))
    #{:check/write-refused-to-others}]
   ["says it refused an entry it created"
    (others-write nil? (constantly sut/write-refused))
    #{:check/write-refused-to-others}]
   ["does not say what became of another identity's change"
    #(assoc % :write-as-other! (fn [_ revision _] (if revision :timeout sut/write-refused)))
    #{:check/write-refused-to-others}]
   ["does not say what became of another identity's new entry"
    #(assoc % :write-as-other! (fn [_ revision _] (if revision sut/write-refused :timeout)))
    #{:check/write-refused-to-others}]
   ["throws" (fn [_] (throw (ex-info "down" {}))) (into core-checks hook-checks)]])

(def ^{:stratum 1} broken-answers
  "Stores whose answers break a promise: what each does, the calls it
   answers itself, and the checks it must fail."
  [["nothing wrong" {} nil]
   ["takes a write at any revision"
    {:write (fn [store k _ entry] (overwrite! store k entry))}
    #{:check/unwritten-key-absent :check/stale-write-refused :check/one-writer-wins
      :check/writes-survive-a-restart}]
   ["lets every racing writer write" {:write (by-thread-write)} #{:check/one-writer-wins}]
   ["takes an old revision whose entry is back"
    {:write (write-by-content (atom {}))}
    #{:check/stale-write-refused}]
   ["takes a write that names no revision"
    {:write (taking-also (fn [named _] (nil? named)))}
    #{:check/stale-write-refused :check/one-writer-wins}]
   ["takes the revision before the last"
    {:write (taking-also (fn [named current] (= named (dec current))))}
    #{:check/stale-write-refused :check/one-writer-wins :check/writes-survive-a-restart}]
   ["takes a revision it has not given"
    {:write (taking-also (fn [named current] (< current (or named 0))))}
    #{:check/stale-write-refused}]
   ["takes a first write that names a revision"
    {:write (fn [store k revision entry]
              (ledger/write-entry! store k (when (:ledger/entry (ledger/read-entry store k)) revision) entry))}
    #{:check/unwritten-key-absent}]
   ["calls a first write that names a revision a conflict, and stores it"
    {:write (fn [store k revision entry]
              (let [answer (ledger/write-entry! store k revision entry)]
                (when (and revision (= ledger/absent (ledger/read-entry store k)))
                  (ledger/write-entry! store k nil entry))
                answer))}
    #{:check/unwritten-key-absent}]
   ["gives every write one revision"
    {:write (comp (given-revision (constantly 1)) ledger/write-entry!)}
    #{:check/writes-read-back :check/stale-write-refused :check/revisions-only-grow
      :check/one-writer-wins :check/writes-survive-a-restart}]
   ["counts its revisions down"
    (renumbered - -)
    #{:check/revisions-only-grow :check/writes-survive-a-restart}]
   ["gives its revisions as text"
    (renumbered str (comp parse-long str))
    #{:check/stale-write-refused :check/revisions-only-grow :check/one-writer-wins
      :check/writes-survive-a-restart :check/cut-off-store-is-unavailable}]
   ["calls a lost race a store it cannot reach"
    {:write (fn [store k revision entry]
              (let [answer (ledger/write-entry! store k revision entry)]
                (if (:ledger/revision answer) answer (refusal :anomalies.agent-environment/ledger-unavailable))))}
    #{:check/unwritten-key-absent :check/stale-write-refused :check/one-writer-wins
      :check/writes-survive-a-restart}]
   ["reads an unwritten key as revision 0"
    {:read (comp #(if (= ledger/absent %) (assoc % :ledger/revision 0) %) ledger/read-entry)}
    #{:check/unwritten-key-absent :check/write-refused-to-others}]
   ["reads instants back as text"
    {:read (comp instants-as-text ledger/read-entry)}
    #{:check/writes-read-back :check/stale-write-refused :check/one-writer-wins
      :check/writes-survive-a-restart :check/write-refused-to-others}]
   ["reads a key it cannot reach as absent"
    {:read (comp #(if (contains? % :ledger/entry) % ledger/absent) ledger/read-entry)}
    #{:check/cut-off-store-is-unavailable}]
   ["cannot be read until something is written"
    (let [written (atom #{})
          once-written (fn [f] (fn [store & args]
                                 (if (@written store) (apply f store args) (refusal :anomalies.agent-environment/ledger-unavailable))))]
      {:write (fn [store k revision entry] (swap! written conj store) (ledger/write-entry! store k revision entry))
       :read (once-written ledger/read-entry)
       :entries (once-written ledger/entries)})
    #{:check/unwritten-key-absent}]
   ["cannot list when it holds nothing"
    {:entries (comp (listing #(if (seq %) % (refusal :anomalies.agent-environment/ledger-unavailable))) ledger/entries)}
    #{:check/unwritten-key-absent}]
   ["lists nothing"
    {:entries (constantly [])}
    #{:check/writes-read-back :check/writes-survive-a-restart :check/cut-off-store-is-unavailable}]
   ["lists each key twice"
    {:entries (comp (listing #(into % %)) ledger/entries)}
    #{:check/writes-read-back :check/writes-survive-a-restart}]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-broken-target-fails-the-checks-for-its-fault-test
  (doseq [[broken change failed] broken-targets]
    (testing broken
      (is (= failed (:check/failed (outcomes #(change (target {})))))))))

(deftest ^{:stratum 2} each-broken-store-fails-the-checks-for-its-fault-test
  (doseq [[broken via failed] broken-answers]
    (testing broken
      (is (= failed (:check/failed (outcomes #(target via))))))))
