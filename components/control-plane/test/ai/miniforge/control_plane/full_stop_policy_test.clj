;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.full-stop-policy-test
  (:require [ai.miniforge.control-plane.full-stop-fixtures :as fixture]
            [ai.miniforge.control-plane.full-stop-policy :as policy]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scenario []
  (fixture/scenario {:workflow/id (random-uuid) :workflow/identity-digest fixture/digest}))

(defn- ^{:stratum 0} permits? [{:keys [action session access decision]}]
  (policy/permits? action session access (assoc decision :access access) fixture/now))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-approval-cannot-substitute-for-scoped-critical-access
  (let [valid (scenario)
        end fixture/now]
    (is (permits? valid))
    (doseq [[path denied] [[[:rbac/permissions :workflows :full-stop] false]
                           [[:rbac/permissions :workflows :full-stop] :yes]
                           [[:rbac/constraints :workflow-patterns] ["not-this-run"]]
                           [[:rbac/constraints :time-windows] [{:start (.minusSeconds end 10) :end end}]]
                           [[:target :target-id] (random-uuid)]
                           [[:policy/digest] (str fixture/digest "\n")]
                           [[:approval/min-approvers] 3]
                           [[:approval/eligible] #{}]]]
      (is (not (permits? (assoc-in valid (into [:access] path) denied))) (str path)))
    (is (not (permits? (assoc-in valid [:session :mfa?] false))))
    (is (not (permits? (assoc-in valid [:session :expires-at] end))))))

(deftest ^{:stratum 1} test-requester-vote-is-explicit-and-counts-at-most-once
  (let [requester (fixture/vote fixture/operator)
        other (fixture/vote (first fixture/approvers))
        votes [:decision :approval/approvers]
        distinct? [:access :approval/require-different-principal?]
        enabled (assoc-in (scenario) distinct? false)
        approved (assoc-in enabled votes [requester other])]
    (is (permits? approved))
    (is (not (permits? (assoc-in approved distinct? true))))
    (is (not (permits? (update-in approved [:access :approval/eligible] disj fixture/operator))))
    (doseq [insufficient [[other] [requester] [requester requester] [requester other requester]]]
      (is (not (permits? (assoc-in enabled votes insufficient)))))))

(deftest ^{:stratum 1} test-approval-requires-distinct-timely-eligible-humans
  (let [{:keys [action session access decision] :as valid} (scenario)
        [alice bob] (:approval/approvers decision)
        deadline (.plusMillis fixture/now (:approval/timeout-ms access))]
    (doseq [votes [[alice] [alice alice] [alice (fixture/vote fixture/operator)]
                   [alice (fixture/vote "unknown")] [alice (assoc bob :decision :rejected)]
                   [alice (assoc bob :timestamp (.minusSeconds fixture/now 1))]
                   [alice (assoc bob :timestamp (.plusSeconds fixture/now 1))]]]
      (is (not (permits? (assoc-in valid [:decision :approval/approvers] votes)))))
    (is (policy/permits? action session access decision (.minusNanos deadline 1)))
    (is (not (policy/permits? action session access decision deadline)))))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.full-stop-policy-test))
