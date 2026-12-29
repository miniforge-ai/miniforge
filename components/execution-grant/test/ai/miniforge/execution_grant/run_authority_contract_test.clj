;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.run-authority-contract-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as fixture]
            [ai.miniforge.file-durability.interface :as durability]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} accept-stop [observed id handle request _budget]
  (is (identical? fixture/root handle))
  (is (= (str id) (:record/id request)))
  (case (:record/operation request)
    :read observed
    :compare-and-write
    (do (is (= (:record/checksum observed) (:record/expected request)))
        (fixture/reply :written (:record/content request)))))

(deftest ^{:stratum 0} test-malformed-stop-input-never-reaches-worker
  (with-redefs [durability/operate-record! (fn [& _] (throw (AssertionError.)))]
    (doseq [request (fixture/invalid-stop-requests)]
      (is (= :invalid-input (:anomaly/type (grant/full-stop-run-authority! fixture/root request)))))))

(deftest ^{:stratum 0} test-mismatched-acknowledgment-does-not-report-admission
  (let [id (random-uuid)
        foreign (fixture/observed (fixture/active (random-uuid)))]
    (with-redefs [durability/operate-record! (constantly (assoc foreign :record/status :created))]
      (is (anomaly/anomaly? (grant/register-run-authority! fixture/root id fixture/now))))))

(deftest ^{:stratum 0} test-mismatched-retained-identity-cannot-authorize-or-be-replaced
  (let [id (random-uuid)
        foreign (fixture/observed (fixture/active (random-uuid)))
        operations (atom [])]
    (with-redefs [durability/operate-record! (fn [_ request _]
                                               (swap! operations conj (:record/operation request))
                                               foreign)]
      (is (anomaly/anomaly? (grant/read-run-authority fixture/root id)))
      (is (anomaly/anomaly? (grant/full-stop-run-authority! fixture/root (fixture/stop-request id))))
      (is (= [:read :read] @operations)))))

(deftest ^{:stratum 0} test-malformed-utf16-stop-never-reaches-compare-and-write
  (let [request (assoc (fixture/stop-request (random-uuid)) :authority/reason (str (char 0xD800)))]
    (with-redefs [durability/operate-record! (fn [_ request _]
                                               (is (= :read (:record/operation request)))
                                               (fixture/reply :missing nil))]
      (is (anomaly/anomaly? (grant/full-stop-run-authority! fixture/root request))))))

(deftest ^{:stratum 0} identified-stop-refuses-missing-or-malformed-digest-before-storage
  (let [request (fixture/stop-request (random-uuid))]
    (with-redefs [durability/operate-record! (fn [& _] (throw (AssertionError.)))]
      (doseq [digest [nil "" (str fixture/identity-digest "\n")]]
        (is (= :invalid-input
               (:anomaly/type (grant/full-stop-identified-run-authority!
                               fixture/root (assoc request :workflow/identity-digest digest)))))))))

(deftest ^{:stratum 0} test-transfer-refuses-unbound-foreign-or-exhausted-ownership-before-writing
  (let [id (random-uuid)
        unbound (fixture/active id)
        foreign (assoc unbound :workflow/identity-digest fixture/other-identity-digest)
        exhausted {:workflow/attempt-id (random-uuid) :authority/fence-generation Long/MAX_VALUE}
        last-owner (assoc unbound :workflow/identity-digest fixture/identity-digest :authority/attempt exhausted)]
    (doseq [[record expected result] [[unbound :authority/unowned :unauthorized]
                                      [foreign :authority/unowned :unauthorized]
                                      [last-owner exhausted :fault]]]
      (with-redefs [durability/operate-record! (fn [_ request _]
                                                 (is (= :read (:record/operation request)))
                                                 (fixture/observed record))]
        (is (= result (:anomaly/type (grant/advance-run-attempt! fixture/root id fixture/identity-digest expected))))))))

(deftest ^{:stratum 0} test-a-partial-owner-is-never-an-initial-claim
  (with-redefs [durability/operate-record! (fn [& _] (throw (AssertionError.)))]
    (doseq [expected [nil {} {:workflow/attempt-id (random-uuid)} {:authority/fence-generation 1}]]
      (is (= :invalid-input (:anomaly/type (grant/advance-run-attempt!
                                            fixture/root (random-uuid) fixture/identity-digest expected)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-stop-compares-against-the-exact-observed-checksum-or-explicit-absence
  (let [id (random-uuid)
        request (fixture/stop-request id)]
    (doseq [observed [(fixture/reply :missing nil) (fixture/observed (fixture/active id))]]
      (with-redefs [durability/operate-record! (partial accept-stop observed id)]
        (is (= (fixture/stopped request) (grant/full-stop-run-authority! fixture/root request)))))))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.run-authority-contract-test))
