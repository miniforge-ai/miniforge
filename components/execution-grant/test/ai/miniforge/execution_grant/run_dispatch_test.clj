;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.run-dispatch-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as fixture]
            [ai.miniforge.file-durability.interface :as durability]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} owner []
  {:workflow/id (random-uuid) :workflow/identity-digest fixture/identity-digest
   :workflow/attempt-id (random-uuid) :authority/fence-generation 1})

(defn- ^{:stratum 0} observed [expected]
  (let [{:workflow/keys [id identity-digest]} expected]
    (fixture/observed (assoc (fixture/active id)
                             :workflow/identity-digest identity-digest
                             :authority/attempt (dissoc expected :workflow/id :workflow/identity-digest)))))

(defn- ^{:stratum 0} refuse-call! [& _] (throw (AssertionError.)))

(defn- ^{:stratum 0} present! [expected-stop reply root id _budget stopped? prepare!]
  (is (identical? fixture/root root))
  (is (string? id))
  (is (identical? expected-stop stopped?))
  (anomaly/let-ok [start! (prepare! reply)] (start!)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-malformed-owner-never-enters-the-storage-boundary
  (let [stopped? (ref false)
        expected (owner)]
    (with-redefs [durability/with-current-record! refuse-call!]
      (doseq [n [nil -1 0 5 1.5 "4"]]
        (is (= :invalid-input (:anomaly/type (grant/with-run-attempt! fixture/root expected stopped? refuse-call! n)))))
      (doseq [invalid [nil (atom false) (ref :open)]]
        (is (= :invalid-input (:anomaly/type (grant/with-run-attempt! fixture/root expected invalid refuse-call!)))))
      (doseq [incomplete (map #(dissoc expected %) (keys expected))]
        (is (= :invalid-input (:anomaly/type (grant/with-run-attempt! fixture/root incomplete stopped? refuse-call!)))))
      (is (= :invalid-input (:anomaly/type (grant/with-run-attempt! fixture/root expected stopped? nil)))))))

(deftest ^{:stratum 1} test-dispatch-requires-all-four-owner-fields-on-the-observed-active-record
  (let [stopped? (ref false)
        expected (owner)
        id (:workflow/id expected)
        unowned (assoc (fixture/active id) :workflow/identity-digest fixture/identity-digest)
        stopped (assoc (fixture/stopped (fixture/stop-request id)) :workflow/identity-digest fixture/identity-digest)]
    (doseq [reply [(observed (assoc expected :workflow/id (random-uuid)))
                   (observed (assoc expected :workflow/identity-digest fixture/other-identity-digest))
                   (observed (assoc expected :workflow/attempt-id (random-uuid)))
                   (observed (update expected :authority/fence-generation inc))
                   (fixture/observed unowned)
                   (fixture/observed stopped)]]
      (with-redefs [durability/with-current-record! (partial present! stopped? reply)]
        (is (anomaly/anomaly? (grant/with-run-attempt! fixture/root expected stopped? refuse-call!)))
        (is (anomaly/anomaly? (grant/with-run-attempt! fixture/root expected stopped? refuse-call! 4)))))
    (with-redefs [durability/with-current-record! (partial present! stopped? (observed expected))]
      (is (= ::started (grant/with-run-attempt! fixture/root expected stopped? #(constantly ::started))))
      (is (anomaly/anomaly? (grant/with-run-attempt! fixture/root expected stopped? fixture/io-failure))))))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.run-dispatch-test))
