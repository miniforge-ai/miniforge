;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.reliability.dependency-batch-test
  "Exercise probe ordering at the public engine boundary."
  (:require [ai.miniforge.failure-classifier.interface :as failure]
            [ai.miniforge.reliability.interface :as rel]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} incident [at]
  (assoc (failure/classify-record {:error/message "Claude 429"})
         :dependency/observed-at at))

(defn- ^{:stratum 0} probe [start end]
  {:dependency/id :anthropic :dependency/probe-started-at start
   :dependency/recovered-at end})

(defn- ^{:stratum 0} compute! [engine incidents probes]
  (get-in (rel/compute-cycle! engine {:dependency/incidents incidents
                                      :dependency/recoveries probes})
          [:dependency-health :anthropic]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-probe-may-only-clear-an-earlier-incident
  (let [engine (rel/create-engine nil)
        earlier #inst "2026-12-28T10:00:00Z"
        start #inst "2026-12-28T10:01:00Z"
        later #inst "2026-12-28T10:02:00Z"
        check (probe start later)]
    (is (nil? (compute! engine [] [check])))
    (let [row (compute! engine [(incident earlier) (incident start)] [check])]
      (is (= :degraded (:dependency/status row)))
      (is (= 1 (:dependency/failure-count row)))
      (is (= start (:dependency/last-observed-at row)))
      (is (= row (compute! engine [] [check])) "a delayed check cannot clear the newer incident"))
    (is (= :healthy (:dependency/status (compute! engine [] [(probe later later)]))))))

(deftest ^{:stratum 1} invalid-probe-times-never-become-explicit-recoveries
  (let [engine (rel/create-engine nil)
        at #inst "2026-12-28T10:00:00Z"
        end #inst "2026-12-28T10:02:00Z"
        row (compute! engine [(incident at)] [])]
    (is (= :degraded (:dependency/status row)))
    (doseq [bad [(probe nil end) (probe "missing" end) (probe end at) (probe end nil)]]
      (is (= row (compute! engine [] [bad (probe at end)]))))
    (is (= :healthy (:dependency/status
                     (compute! engine [] [(dissoc (probe at end) :dependency/probe-started-at)]))))))

(deftest ^{:stratum 1} test-success-needs-the-same-provider-and-retryable-evidence
  (let [engine (rel/create-engine nil)
        at #inst "2026-12-28T10:00:00Z"
        later #inst "2026-12-28T10:02:00Z"
        check (probe later later)
        earlier (incident at)
        row (compute! engine [earlier] [])]
    (is (= row (compute! engine [] [(assoc check :dependency/id :openai)])))
    (let [blocked (assoc earlier :dependency/retryability :operator-action)
          current (compute! engine [blocked] [check])]
      (is (= 2 (:dependency/failure-count current)))
      (is (= :operator-action-required (:dependency/status current)))
      (is (= current (compute! engine [] [check]))))))

(deftest ^{:stratum 1} test-incomparable-evidence-cannot-prove-recovery
  (let [engine (rel/create-engine nil)
        at #inst "2000-01-01T10:00:00Z"
        check (probe at at)
        row (compute! engine [(incident "missing")] [check "bad" nil])]
    (is (inst? (:dependency/last-observed-at row)))
    (is (= :degraded (:dependency/status row)))
    (is (= row (compute! engine [] [check])))))

(comment ::dependency-batch-test)
