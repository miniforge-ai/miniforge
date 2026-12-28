;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.signed-envelope-test
  "Commit refuses a proposal whose allowing envelope the runtime did not
   sign: missing, naming another id, refusing, or altered after signing."
  (:require
   [ai.miniforge.effect-transaction.fixtures :as fixture]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.effect-transaction.store :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} allowing {:envelope/id #uuid "00000000-0000-0000-0000-0000000000e1"
                             :envelope/decision :allow})

(defn- ^{:stratum 0} propose-with!
  "Propose the effect `g` authorizes, naming `envelope-id` and carrying `envelope`."
  [dir g envelope-id envelope]
  (fx/propose! dir (cond-> {:effect-id (get-in g [:grant/scope :effect/id])
                            :effect-class :effect/merge
                            :grant-id (:grant/id g)
                            :envelope-id envelope-id
                            :proposal fixture/merge-proposal}
                     envelope (assoc :envelope envelope))
               fixture/now))

(defn- ^{:stratum 0} commit-calls
  "Commit `t` under `g`; return the record and how many times the effect ran."
  [dir t g]
  (let [calls (atom 0)
        done (fx/commit-current! dir (:effect/id t) (constantly g) (constantly fixture/now)
                                 (fn [_] (swap! calls inc) {:effect/outcome :succeeded}))]
    [done @calls]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} an-unsigned-or-refusing-envelope-never-runs-the-effect-test
  (doseq [[label envelope-id envelope]
          [[:missing (:envelope/id allowing) nil]
           [:unsigned (:envelope/id allowing) allowing]
           [:other-id (random-uuid) (fx/sign-envelope allowing)]
           [:refusing (:envelope/id allowing) (fx/sign-envelope (assoc allowing :envelope/decision :deny))]
           [:altered (:envelope/id allowing)
            (assoc (fx/sign-envelope (assoc allowing :envelope/decision :deny)) :envelope/decision :allow)]]]
    (testing (name label)
      (let [dir (fixture/tmp-dir)
            g (fixture/merge-grant)
            t (propose-with! dir g envelope-id envelope)
            calls (atom 0)
            done (fx/commit-current! dir (:effect/id t) (constantly g) (constantly fixture/now)
                                     (fn [_] (swap! calls inc) {:effect/outcome :succeeded}))]
        (is (= :failed (:effect/state done)))
        (is (str/includes? (str (:effect/failure done)) "envelope-unsigned"))
        (is (zero? @calls))))))

(deftest ^{:stratum 1} a-signed-allowing-envelope-commits-test
  (let [dir (fixture/tmp-dir)
        g (fixture/merge-grant)
        envelope (fx/sign-envelope allowing)
        [done calls] (commit-calls dir (propose-with! dir g (:envelope/id envelope) envelope) g)]
    (is (= :succeeded (:effect/state done)) "the positive control for the refusals above")
    (is (= 1 calls))))

(deftest ^{:stratum 1} a-record-stored-before-signatures-named-their-key-commits-test
  (let [dir (fixture/tmp-dir)
        g (fixture/merge-grant)
        envelope (update (fx/sign-envelope allowing) :envelope/signature :signature/value)
        t (propose-with! dir g (:envelope/id envelope) envelope)
        _ (store/transition! dir t (update t :effect/signature :signature/value))
        stored (fx/read-record dir (:effect/id t))
        [done calls] (commit-calls dir stored g)]
    (is (every? string? [(:effect/signature stored) (get-in stored [:effect/envelope :envelope/signature])]))
    (is (= :succeeded (:effect/state done)))
    (is (= 1 calls))))

(deftest ^{:stratum 1} a-custody-that-cannot-sign-lets-no-effect-run-test
  (testing "given a directory where the key file should be → the envelope and the record stay unsigned, and commit refuses"
    (let [dir (fixture/tmp-dir)
          g (fixture/merge-grant)
          down (constantly (signing/file-custody dir))
          envelope (with-redefs [signing/runtime-custody down] (fx/sign-envelope allowing))
          t (with-redefs [signing/runtime-custody down]
              (propose-with! dir g (:envelope/id allowing) (fx/sign-envelope allowing)))]
      (is (= allowing envelope))
      (is (= :proposed (:effect/state t)))
      (is (not (contains? t :effect/signature)))
      (is (= [:failed 0] (update (commit-calls dir t g) 0 :effect/state))))))

(deftest ^{:stratum 1} a-record-signed-under-another-key-never-runs-test
  (let [dir (fixture/tmp-dir)
        g (fixture/merge-grant)
        t (with-redefs [signing/runtime-custody (constantly (signing/memory-custody))]
            (propose-with! dir g (:envelope/id allowing) (fx/sign-envelope allowing)))]
    (is (map? (:effect/signature t)))
    (is (= [:failed 0] (update (commit-calls dir t g) 0 :effect/state)))))

(deftest ^{:stratum 1} a-record-changed-in-the-store-never-runs-test
  (doseq [[label change]
          [[:swapped-proposal #(assoc-in % [:effect/proposal :pr/number] 8)]
           [:copied-envelope #(let [other (fx/sign-envelope {:envelope/id (random-uuid)
                                                             :envelope/decision :allow})]
                                (assoc % :effect/envelope other
                                       :effect/envelope-id (:envelope/id other)))]]]
    (testing (name label)
      (let [dir (fixture/tmp-dir)
            g (fixture/merge-grant)
            envelope (fx/sign-envelope allowing)
            t (propose-with! dir g (:envelope/id envelope) envelope)
            _ (store/transition! dir t (change t))
            [done calls] (commit-calls dir t g)]
        (is (= :failed (:effect/state done)))
        (is (str/includes? (str (:effect/failure done)) "envelope-unsigned"))
        (is (zero? calls))))))

(deftest ^{:stratum 1} a-signed-allowing-envelope-survives-the-store-test
  (let [dir (fixture/tmp-dir)
        g (fixture/merge-grant)
        envelope (fx/sign-envelope (assoc allowing :envelope/at fixture/now))
        t (propose-with! dir g (:envelope/id envelope) envelope)]
    (is (fx/envelope-signed? (:effect/envelope (fx/read-record dir (:effect/id t))))
        "the envelope's instant round-trips the store without breaking its signature")))

(deftest ^{:stratum 1} the-stored-envelope-instant-is-the-one-the-binding-signs-test
  (doseq [[label at stored-at]
          [[:date (Date. (inst-ms fixture/now)) fixture/now]
           [:nanosecond-instant (Instant/parse "2026-08-01T00:00:00.123456789Z")
            (Instant/parse "2026-08-01T00:00:00.123Z")]]]
    (testing (name label)
      (let [dir (fixture/tmp-dir)
            g (fixture/merge-grant)
            envelope (fx/sign-envelope (assoc allowing :envelope/at at))
            t (propose-with! dir g (:envelope/id envelope) envelope)
            stored (fx/read-record dir (:effect/id t))
            [done calls] (commit-calls dir t g)]
        (is (= t stored) "propose! returns the record the store reads back")
        (is (= stored-at (get-in stored [:effect/envelope :envelope/at])))
        (is (= :succeeded (:effect/state done)) "the unchanged proposal commits")
        (is (= 1 calls))))))

(deftest ^{:stratum 1} a-proposal-holding-a-date-commits-test
  ;; The OPSV PR proposal holds a copy of its envelope whose :envelope/at is a
  ;; java.util.Date. The store keeps every instant as an Instant, so the binding
  ;; signs the proposal in that form and still verifies at commit.
  (let [dir (fixture/tmp-dir)
        g (fixture/merge-grant)
        envelope (fx/sign-envelope allowing)
        copy (assoc envelope :envelope/at (Date. (inst-ms fixture/now)))
        t (fx/propose! dir {:effect-id (get-in g [:grant/scope :effect/id]) :effect-class :effect/merge
                            :grant-id (:grant/id g) :envelope-id (:envelope/id envelope) :envelope envelope
                            :proposal (assoc fixture/merge-proposal :opsv/envelope copy)}
                       fixture/now)
        stored (fx/read-record dir (:effect/id t))
        [done calls] (commit-calls dir t g)]
    (is (= t stored) "propose! returns the record the store reads back")
    (is (= :succeeded (:effect/state done)))
    (is (= 1 calls))))

(deftest ^{:stratum 1} a-proposal-that-cannot-be-signed-is-refused-test
  (doseq [[label value] [[:char \x] [:lone-surrogate (str (char 0xD800))]
                         [:nested-past-the-stack (reduce (fn [v _] {:n v}) {} (range 100000))]]]
    (testing (name label)
      (let [dir (fixture/tmp-dir)
            g (fixture/merge-grant)
            envelope (fx/sign-envelope allowing)
            refused (fx/propose! dir {:effect-id (get-in g [:grant/scope :effect/id])
                                      :effect-class :effect/merge
                                      :grant-id (:grant/id g)
                                      :envelope-id (:envelope/id envelope)
                                      :envelope envelope
                                      :proposal (assoc fixture/merge-proposal :pr/title value)}
                                 fixture/now)]
        (is (= :invalid-input (:anomaly/type refused)) "an anomaly, not a thrown exception")
        (is (empty? (fx/list-records dir)) "nothing is recorded")))))

(deftest ^{:stratum 1} an-envelope-that-cannot-be-signed-is-returned-unsigned-test
  (doseq [[label value] [[:lone-surrogate (str (char 0xD800))] [:char \x]]]
    (testing (name label)
      (let [dir (fixture/tmp-dir)
            g (fixture/merge-grant)
            envelope (fx/sign-envelope
                      (assoc allowing :envelope/obligations
                             [{:obligation/type :obligation/audit-recorded :obligation/detail value}]))
            refused (propose-with! dir g (:envelope/id envelope) envelope)]
        (is (not (contains? envelope :envelope/signature)) "returned unsigned, not thrown")
        (is (= :invalid-input (:anomaly/type refused)) "propose! returns its anomaly")
        (is (empty? (fx/list-records dir)) "nothing is recorded")))))

(deftest ^{:stratum 1} an-envelope-verifies-after-its-instant-becomes-a-millisecond-date-test
  (let [at (Instant/parse "2026-09-27T00:00:00.123456789Z")
        envelope (fx/sign-envelope (assoc allowing :envelope/at at))]
    (is (fx/envelope-signed? (assoc envelope :envelope/at (Date. (inst-ms at))))
        "the copy the OPSV PR receipt keeps still verifies")
    (is (not (fx/envelope-signed? (assoc envelope :envelope/at (Date. (inc (inst-ms at)))))))
    (is (not (fx/envelope-signed? (assoc envelope :envelope/at (str at))))
        "a timestamp that is not inst? fails verification without throwing")))
