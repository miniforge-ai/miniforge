;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.conformance-test
  (:require
   [ai.miniforge.audit-sink.conformance-targets :as targets]
   [ai.miniforge.audit-sink.interface :as sut]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} roundtrip-check :check/append-read-roundtrip)

(def ^{:stratum 0 :private true} detection-faults
  "Each detection check, and the chain fault the in-memory sink reports
   for it."
  {:check/rewritten-middle-entry-detected :chain/unlinked
   :check/rewritten-last-entry-detected :chain/checkpoint-mismatch
   :check/deleted-newest-entries-detected :chain/missing})

(defn ^{:stratum 0} outcomes [results]
  (into {} (map (juxt :check/id :check/outcome)) results))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} every-check [outcome]
  (zipmap (cons roundtrip-check (keys detection-faults)) (repeat outcome)))

(deftest ^{:stratum 1} a-sink-that-renumbers-after-a-restart-fails-the-roundtrip-test
  (testing "given a sink that numbers from 1 again after a restart → the roundtrip fails"
    (is (= :check/failed
           (get (outcomes (sut/run-conformance {:make-target targets/renumbering-target})) roundtrip-check)))))

(deftest ^{:stratum 1} a-sink-that-loses-later-appends-fails-the-roundtrip-test
  (testing "given a sink whose appends after a restart do not survive the next → the roundtrip fails"
    (is (= :check/failed
           (get (outcomes (sut/run-conformance {:make-target targets/split-storage-target})) roundtrip-check)))))

(deftest ^{:stratum 1} a-sink-with-one-digest-for-every-entry-fails-the-roundtrip-test
  (testing "given a sink that gives every entry the same digest → the roundtrip fails"
    (is (= :check/failed
           (get (outcomes (sut/run-conformance {:make-target targets/one-digest-target})) roundtrip-check)))))

(deftest ^{:stratum 1} a-sink-that-ignores-a-range-end-fails-the-roundtrip-test
  (testing "given a sink that reads past the end a range names → the roundtrip fails"
    (is (= :check/failed
           (get (outcomes (sut/run-conformance {:make-target targets/endless-target})) roundtrip-check)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-memory-sink-passes-every-check-test
  (testing "given the in-memory sink → every check passes, each detection by its own fault"
    (let [results (sut/run-conformance {:make-target targets/memory-target})]
      (is (= (every-check :check/passed) (outcomes results)) (pr-str results))
      (is (= detection-faults
             (into {} (keep (fn [{:check/keys [id detail]}]
                              (when-let [fault (:fault detail)] [id fault])))
                   results))))))

(deftest ^{:stratum 2} a-sink-that-checks-nothing-fails-detection-test
  (testing "given a sink that reads back whatever it holds → the roundtrip passes and every detection check fails"
    (is (= (assoc (every-check :check/failed) roundtrip-check :check/passed)
           (outcomes (sut/run-conformance {:make-target targets/trusting-target}))))))

(deftest ^{:stratum 2} a-target-without-hooks-leaves-detection-unrun-test
  (testing "given a target with no tampering hooks → the detection checks are unrun, never passed"
    (is (= (assoc (every-check :check/unrun) roundtrip-check :check/passed)
           (outcomes (sut/run-conformance {:make-target #(dissoc (targets/memory-target) :rewrite! :delete!)}))))))

(deftest ^{:stratum 2} a-sink-that-throws-fails-each-check-test
  (testing "given a sink that throws → each check fails with what it threw, and every check still runs"
    (let [results (sut/run-conformance {:make-target targets/throwing-target})]
      (is (= (every-check :check/failed) (outcomes results)))
      (is (every? #(str/includes? (get-in % [:check/detail :thrown] "") targets/thrown-message) results)))))

(deftest ^{:stratum 2} a-target-that-refuses-tampering-passes-detection-test
  (testing "given storage that refuses every rewrite and deletion → every check passes, each detection by its refusal"
    (let [results (sut/run-conformance {:make-target targets/refusing-target})]
      (is (= (every-check :check/passed) (outcomes results)))
      (is (= (zipmap (keys detection-faults) (repeat true))
             (into {} (keep (fn [{:check/keys [id detail]}]
                              (when (contains? detail :refused?) [id (:refused? detail)])))
                   results))))))

(deftest ^{:stratum 2} a-refusal-that-made-the-change-fails-detection-test
  (testing "given hooks that make each change and report it refused → every detection check fails"
    (is (= (assoc (every-check :check/failed) roundtrip-check :check/passed)
           (outcomes (sut/run-conformance {:make-target targets/misreporting-target}))))))

(deftest ^{:stratum 2} a-deletion-refused-in-part-is-left-to-detect-test
  (testing "given storage that keeps the newest entry and deletes the others → the deletion is detected, not taken as refused"
    (let [results (sut/run-conformance {:make-target targets/newest-kept-target})
          deletion (first (filter #(= :check/deleted-newest-entries-detected (:check/id %)) results))]
      (is (= (every-check :check/passed) (outcomes results)))
      (is (= {:refused? false :fault :chain/missing}
             (select-keys (:check/detail deletion) [:refused? :fault]))))))

(deftest ^{:stratum 2} a-sink-checking-only-up-to-a-range-end-fails-detection-test
  (testing "given a sink whose bounded reads check the chain only up to the range's end → the roundtrip passes and every detection check fails"
    (is (= (assoc (every-check :check/failed) roundtrip-check :check/passed)
           (outcomes (sut/run-conformance {:make-target targets/prefix-only-target}))))))

(deftest ^{:stratum 2} a-sink-caching-an-earlier-failure-still-fails-detection-test
  (testing "given a sink checking only up to a range's end that repeats a failure an earlier read through it found → every detection check fails"
    (is (= (assoc (every-check :check/failed) roundtrip-check :check/passed)
           (outcomes (sut/run-conformance {:make-target targets/failure-caching-prefix-only-target}))))))

(deftest ^{:stratum 2} a-misreported-refusal-fails-detection-whatever-a-bounded-read-gives-test
  (testing "given hooks that make each change and report it refused, over a sink checking only up to a range's end → every detection check fails"
    (is (= (assoc (every-check :check/failed) roundtrip-check :check/passed)
           (outcomes (sut/run-conformance {:make-target targets/misreporting-prefix-only-target}))))))

(deftest ^{:stratum 2} a-refusal-fails-detection-when-a-bounded-read-is-wrong-test
  (testing "given storage that refuses every change, over a sink reading past a range's end → every check fails"
    (is (= (every-check :check/failed)
           (outcomes (sut/run-conformance {:make-target targets/refusing-endless-target}))))))

(deftest ^{:stratum 2} a-malformed-chain-broken-anomaly-fails-detection-test
  (testing "given a sink whose anomalies are maps holding only the chain-broken subtype → every detection check fails"
    (is (= (assoc (every-check :check/failed) roundtrip-check :check/passed)
           (outcomes (sut/run-conformance {:make-target targets/subtype-only-target}))))))

(deftest ^{:stratum 2} a-chain-broken-anomaly-without-a-fault-passes-detection-test
  (testing "given a sink whose chain-broken anomalies name no fault → every check passes"
    (is (= (every-check :check/passed)
           (outcomes (sut/run-conformance {:make-target targets/faultless-target}))))))

(deftest ^{:stratum 2} a-target-that-cannot-be-made-fails-each-check-test
  (testing "given a make-target that throws → each check fails with what it threw, and every check still runs"
    (let [results (sut/run-conformance {:make-target #(throw (ex-info targets/thrown-message {}))})]
      (is (= (every-check :check/failed) (outcomes results)))
      (is (every? #(str/includes? (get-in % [:check/detail :thrown] "") targets/thrown-message) results)))))

(deftest ^{:stratum 2} a-sink-that-caches-its-writes-passes-every-check-test
  (testing "given a sink that serves reads from its own writes until a restart → every check passes"
    (is (= (every-check :check/passed)
           (outcomes (sut/run-conformance {:make-target targets/caching-target}))))))
