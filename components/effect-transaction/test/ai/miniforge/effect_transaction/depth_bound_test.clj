;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.effect-transaction.depth-bound-test
  "The store refuses a record nested past `wire-text/max-depth` as
   `:invalid-input` and writes nothing. Without the bound, writing a record
   nested about 100,000 levels deep threw StackOverflowError, an Error that
   escaped `propose!` and every lifecycle write instead of an anomaly. A
   store file nested that deep reads as the corrupt-record anomaly."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.fixtures :as fixture]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.effect-transaction.store :as store]
   [ai.miniforge.effect-transaction.wire-text :as wire-text]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.util ArrayList]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} past-the-bound (inc wire-text/max-depth))

(def ^{:stratum 0} signing-max-depth
  "runtime-signing's bound: its canonical encoder refuses a value nested
   deeper, so no record the runtime signs nests deeper."
  64)

(def ^{:stratum 0} proposal-value-depth
  "Depth of a proposal's values in its record: the record is depth 0."
  2)

(def ^{:stratum 0} observed-depth
  "Depth of `:effect/observed` in its record."
  1)

(def ^{:stratum 0} too-deep-subtype :anomalies.effect-transaction/too-deep)

(def ^{:stratum 0} too-large-subtype :anomalies.effect-transaction/too-large)

(def ^{:stratum 0} read-failed-subtype :anomalies.effect-transaction/read-failed)

(def ^{:stratum 0} check-timeout-ms
  "How long a test waits for the store to answer, so a walk that realizes an
   infinite sequence fails the test instead of hanging the suite."
  10000)

(def ^{:stratum 0} timed-out {:result ::timed-out})

(defn ^{:stratum 0} as-map-value [v] {:nest/inner v})

(defn ^{:stratum 0} as-map-key [v] {v :nest/key})

(defn ^{:stratum 0} as-java-list [v] (ArrayList. [v]))

(defn ^{:stratum 0} wrapped
  "`leaf` inside one collection per fn in `wraps`, the first innermost."
  [wraps leaf]
  (reduce (fn [inner wrap] (wrap inner)) leaf wraps))

(defn ^{:stratum 0} succeed-observing
  [observed]
  {:effect/outcome :succeeded
   :effect/observed observed})

(deftest ^{:stratum 0} parts-past-the-bound-are-refused-test
  (testing "a value of exactly max-parts parts, itself one of them, is within it"
    (is (nil? (wire-text/past-bound (vec (repeat (dec wire-text/max-parts) 0))))))
  (testing "one part more is past it"
    (is (= :parts (wire-text/past-bound (vec (repeat wire-text/max-parts 0)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} each-kind
  "One level of each kind the bound counts, innermost first."
  [as-map-value as-map-key hash-set list vector])

(defn ^{:stratum 1} nested-at
  "A value placed at depth `at` in its record whose deepest part sits at
   `depth`, one level per fn in `kinds`."
  [at depth kinds]
  (wrapped (take (- depth at) kinds) :leaf))

(deftest ^{:stratum 1} infinite-sequence-at-the-bound-is-refused-test
  ;; The sequence sits at `max-depth`, so its first item is past the bound.
  ;; The store must refuse it without realizing the rest.
  (let [levels (- wire-text/max-depth proposal-value-depth)
        nested (wrapped (repeat levels vector) (repeat :leaf))
        pending (future (fixture/propose-in-new-store! (fixture/proposal-holding nested)))
        {:keys [result records]} (deref pending check-timeout-ms timed-out)]
    (future-cancel pending)
    (is (not= ::timed-out result) "the store answered before the timeout")
    (is (= too-deep-subtype (anomaly/subtype result)))
    (is (= [] records))))

(deftest ^{:stratum 1} proposal-nested-far-past-the-bound-is-refused-test
  (let [nested (wrapped (repeat fixture/far-past-the-bound vector) :leaf)
        {:keys [result records]} (fixture/propose-in-new-store! (fixture/proposal-holding nested))]
    (is (= :invalid-input (:anomaly/type result)))
    (is (= too-deep-subtype (anomaly/subtype result)))
    (is (= [] records) "nothing was recorded")))

(deftest ^{:stratum 1} store-file-nested-far-past-the-bound-reads-as-corrupt-test
  ;; The store never writes such a file; a foreign or tampered one overflowed
  ;; the EDN reader, and StackOverflowError escaped every read.
  (let [dir (fixture/tmp-dir)
        id (random-uuid)]
    (spit (store/record-file dir id) (fixture/nested-brackets fixture/far-past-the-bound) :encoding "UTF-8")
    (is (= read-failed-subtype (anomaly/subtype (fx/read-record dir id))))
    (is (= read-failed-subtype (anomaly/subtype (fx/list-records dir))))))

(deftest ^{:stratum 1} infinite-sequence-above-the-bound-is-refused-test
  ;; Every item sits within max-depth, so only the part count ends the walk.
  (let [pending (future (fixture/propose-in-new-store! (fixture/proposal-holding (repeat :leaf))))
        {:keys [result records]} (deref pending check-timeout-ms timed-out)]
    (future-cancel pending)
    (is (not= ::timed-out result) "the store answered before the timeout")
    (is (= too-large-subtype (anomaly/subtype result)))
    (is (= [] records))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} record-at-the-bound-stores-and-reads-back-test
  (doseq [depth (distinct [signing-max-depth wire-text/max-depth])]
    (testing (str "nested to depth " depth)
      (let [proposal (fixture/proposal-holding (nested-at proposal-value-depth depth (cycle each-kind)))
            {:keys [result records]} (fixture/propose-in-new-store! proposal)]
        (is (= proposal (:effect/proposal result)))
        (is (= [result] records) "it reads back as stored")))))

(deftest ^{:stratum 2} record-one-level-past-the-bound-is-refused-test
  (testing "every kind of collection counts one level"
    (let [nested (nested-at proposal-value-depth past-the-bound (cycle each-kind))
          {:keys [result records]} (fixture/propose-in-new-store! (fixture/proposal-holding nested))]
      (is (= :invalid-input (:anomaly/type result)))
      (is (= too-deep-subtype (anomaly/subtype result)))
      (is (= [] records))))
  (testing "a Java list counts: the printer writes it as an EDN vector"
    (let [nested (nested-at proposal-value-depth past-the-bound (repeat as-java-list))
          {:keys [result records]} (fixture/propose-in-new-store! (fixture/proposal-holding nested))]
      (is (= too-deep-subtype (anomaly/subtype result)))
      (is (= [] records)))))

(deftest ^{:stratum 2} lifecycle-write-past-the-bound-is-refused-test
  (let [dir (fixture/tmp-dir)
        {t :transaction} (fixture/merge-case! dir)
        observed (nested-at observed-depth past-the-bound (cycle each-kind))
        failed (assoc t :effect/state :failed :effect/observed observed)
        result (store/transition! dir t failed)]
    (is (= too-deep-subtype (anomaly/subtype result)))
    (is (= t (fx/read-record dir (:effect/id t))) "the stored record is unchanged")))

(deftest ^{:stratum 2} commit-refuses-an-observation-nested-past-the-bound-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        observed (nested-at observed-depth fixture/far-past-the-bound (cycle each-kind))
        report (succeed-observing observed)
        result (fx/commit! dir t g fixture/no-usage fixture/now (constantly report))
        stored (fx/read-record dir (:effect/id t))]
    (is (= too-deep-subtype (anomaly/subtype result)))
    (is (= :committing (:effect/state stored)) "the claim stays, for reconcile to settle")
    (is (not (contains? stored :effect/observed)))))

(deftest ^{:stratum 2} reconcile-refuses-an-answer-nested-past-the-bound-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        unknown (fx/commit! dir t g fixture/no-usage fixture/now
                            (partial fixture/throw-exception! "connection reset"))
        observed (nested-at observed-depth fixture/far-past-the-bound (cycle each-kind))
        answer (fixture/probe-answer observed true)
        result (fx/reconcile! dir unknown (constantly answer) fixture/later)]
    (is (= too-deep-subtype (anomaly/subtype result)))
    (is (= unknown (fx/read-record dir (:effect/id t))) "the stored record is unchanged")))
