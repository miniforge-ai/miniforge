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
(ns ai.miniforge.dag-executor.result-test
  "Unit tests for result monad helpers."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.dag-executor.result :as result]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; Result creation tests
;; ============================================================================
(deftest ^{:stratum 0} ok-test
  (testing "ok creates success result"
    (let [r (result/ok {:value 42})]
      (is (map? r))
      (is (:ok? r))
      (is (= {:value 42} (:data r))))))

(deftest ^{:stratum 0} err-test
  (testing "err creates error result with code and message"
    (let [r (result/err :not-found "Item not found")]
      (is (map? r))
      (is (not (:ok? r)))
      (is (= :not-found (get-in r [:error :code])))
      (is (= "Item not found" (get-in r [:error :message])))))

  (testing "err accepts optional data"
    (let [r (result/err :validation-failed "Invalid input" {:field :email})]
      (is (= {:field :email} (get-in r [:error :data]))))))

;; ============================================================================
;; Result predicate tests
;; ============================================================================
(deftest ^{:stratum 0} ok?-test
  (testing "ok? returns true for success results"
    (is (result/ok? (result/ok {})))
    (is (result/ok? (result/ok {:x 1}))))

  (testing "ok? returns false for error results"
    (is (not (result/ok? (result/err :error "failed"))))))

(deftest ^{:stratum 0} err?-test
  (testing "err? returns true for error results"
    (is (result/err? (result/err :error "failed"))))

  (testing "err? returns false for success results"
    (is (not (result/err? (result/ok {}))))))

;; ============================================================================
;; Unwrap tests
;; ============================================================================
(deftest ^{:stratum 0} unwrap-test
  (testing "unwrap returns data from ok result"
    (is (= {:value 42} (result/unwrap (result/ok {:value 42})))))

  (testing "unwrap throws on error result"
    (is (thrown? clojure.lang.ExceptionInfo
                 (result/unwrap (result/err :error "failed"))))))

(deftest ^{:stratum 0} unwrap-or-test
  (testing "unwrap-or returns data from ok result"
    (is (= {:value 42} (result/unwrap-or (result/ok {:value 42}) :default))))

  (testing "unwrap-or returns default on error result"
    (is (= :default (result/unwrap-or (result/err :error "failed") :default)))))

(deftest ^{:stratum 0} unwrap-anomaly-test
  (testing "unwrap-anomaly returns data from ok result"
    (is (= {:value 42} (result/unwrap-anomaly (result/ok {:value 42})))))

  (testing "unwrap-anomaly carries an error result's message as the anomaly message"
    (is (= "Exceeded 5 redirects"
           (:anomaly/message (result/unwrap-anomaly (result/err :merge-failed "Exceeded 5 redirects")))))))

;; ============================================================================
;; Transform tests
;; ============================================================================
(deftest ^{:stratum 0} map-ok-test
  (testing "map-ok transforms data in ok result"
    (let [r (result/ok {:value 10})
          r2 (result/map-ok r #(update % :value inc))]
      (is (result/ok? r2))
      (is (= {:value 11} (:data r2)))))

  (testing "map-ok passes through error"
    (let [r (result/err :error "failed")
          r2 (result/map-ok r #(update % :value inc))]
      (is (result/err? r2)))))

(deftest ^{:stratum 0} map-err-test
  (testing "map-err transforms error in err result"
    (let [r (result/err :error "failed")
          r2 (result/map-err r #(assoc % :wrapped true))]
      (is (result/err? r2))
      (is (:wrapped (:error r2)))))

  (testing "map-err passes through ok result"
    (let [r (result/ok {:value 42})
          r2 (result/map-err r #(assoc % :wrapped true))]
      (is (result/ok? r2))
      (is (= {:value 42} (:data r2))))))

;; ============================================================================
;; Chaining tests
;; ============================================================================
(deftest ^{:stratum 0} and-then-test
  (testing "and-then applies function to ok result"
    (let [r (result/ok {:value 10})
          r2 (result/and-then r (fn [data]
                                  (result/ok {:value (* 2 (:value data))})))]
      (is (result/ok? r2))
      (is (= {:value 20} (:data r2)))))

  (testing "and-then passes through error result"
    (let [r (result/err :error "failed")
          r2 (result/and-then r (fn [_] (result/ok {:value 999})))]
      (is (result/err? r2))
      (is (= :error (get-in r2 [:error :code]))))))

(deftest ^{:stratum 0} or-else-test
  (testing "or-else applies function to error result"
    (let [r (result/err :not-found "not found")
          r2 (result/or-else r (fn [_] (result/ok {:default true})))]
      (is (result/ok? r2))
      (is (= {:default true} (:data r2)))))

  (testing "or-else passes through ok result"
    (let [r (result/ok {:value 42})
          r2 (result/or-else r (fn [_] (result/ok {:default true})))]
      (is (result/ok? r2))
      (is (= {:value 42} (:data r2))))))

;; ============================================================================
;; Collection helpers
;; ============================================================================
(deftest ^{:stratum 0} collect-test
  (testing "collect returns ok with all data when all results are ok"
    (let [results [(result/ok {:a 1}) (result/ok {:b 2}) (result/ok {:c 3})]
          collected (result/collect results)]
      (is (result/ok? collected))
      (is (= [{:a 1} {:b 2} {:c 3}] (:data collected)))))

  (testing "collect returns first error when any result is error"
    (let [results [(result/ok {:a 1})
                   (result/err :error "failed")
                   (result/ok {:c 3})]
          collected (result/collect results)]
      (is (result/err? collected))
      (is (= :error (get-in collected [:error :code]))))))

;; ============================================================================
;; Error codes
;; ============================================================================
(deftest ^{:stratum 0} error-codes-test
  (testing "error-codes contains standard codes"
    (is (contains? result/error-codes :invalid-state))
    (is (contains? result/error-codes :task-not-found))
    (is (contains? result/error-codes :budget-exhausted))
    (is (contains? result/error-codes :ci-failed))
    (is (contains? result/error-codes :merge-failed))))

;; ============================================================================
;; Rich comment for REPL testing
;; ============================================================================
(comment
  (result/ok {:value 42})
  (result/err :not-found "not found")

  (-> (result/ok {:value 10})
      (result/map-ok #(update % :value * 2))
      (result/and-then (fn [{:keys [value]}]
                         (if (> value 15)
                           (result/ok {:result :big})
                           (result/ok {:result :small})))))

  :leave-this-here)
