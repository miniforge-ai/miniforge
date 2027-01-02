;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.plan-preview-test
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.opsv.interface :as opsv]
            [ai.miniforge.phase-opsv.governance :as governance]
            [ai.miniforge.phase-opsv.governance-fixtures :as fixture]
            [ai.miniforge.phase-opsv.interface.plan :as plan]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} preview-uses-the-real-gates-but-cannot-create-a-decision
  (let [{:execution/keys [input opts] :as ctx} (fixture/context)
        assessment (plan/assess input)
        known (select-keys assessment [:opsv/experiment-pack-hash])
        actual (governance/evaluate ctx known)
        preview (with-redefs [effect/sign-envelope (fn [_] (is false))]
                  (plan/preview-gates opts input))
        statuses (:opsv/gate-preview preview)
        evidence (last statuses)]
    (is (= assessment (dissoc preview :policy/revision :opsv/gate-preview)))
    (is (= (:policy/revision fixture/policy) (:policy/revision preview)))
    (is (= opsv/opsv-gate-ids (mapv :gate/id statuses)))
    (is (= (:opsv/gate-results actual) (mapv #(dissoc % :gate/remediation) statuses)))
    (is (every? :gate/passed? (butlast statuses)))
    (is (false? (:gate/passed? evidence)))
    (is (= [:complete-evidence] (mapv :action (:gate/remediation evidence))))))

(deftest ^{:stratum 0} planning-cannot-supply-evidence-policy-or-an-event-sink
  (let [{:execution/keys [input opts]} (fixture/context)
        stream (events/create-event-stream {:sinks []})
        hostile (assoc input :opsv/governance fixture/policy :opsv/evidence fixture/verified
                       :event-stream stream :opsv/decision-envelope :allow)
        inject (fn [policy] (assoc policy :event-stream stream :opsv/evidence fixture/verified))
        configured (update-in opts [:opsv/governance :policy/context] inject)]
    (is (= (plan/preview-gates opts input) (plan/preview-gates configured hostile)))
    (is (empty? (events/get-events stream)))
    (doseq [policy [nil false {} (dissoc fixture/policy :policy/revision)]]
      (is (= :invalid-input (:anomaly/type (plan/preview-gates {:opsv/governance policy} hostile)))))
    (is (= :invalid-input (:anomaly/type (plan/preview-gates opts {}))))))

(deftest ^{:stratum 0} remediation-explains-the-refusal-without-exporting-policy
  (let [{:execution/keys [input opts]} (fixture/context)
        path [:opsv/governance :policy/context :opsv/blast-radius-limits :max-node-delta]
        preview (plan/preview-gates (assoc-in opts path 0) input)
        blast (first (filter #(= :blast-radius (:gate/id %)) (:opsv/gate-preview preview)))
        guidance (first (:gate/remediation blast))]
    (is (false? (:gate/passed? blast)))
    (is (= #{:reason-code :action :summary} (set (keys guidance))))
    (is (= :reduce-blast-radius (:action guidance)))
    (is (= :blast-radius-limit-exceeded (:reason-code guidance)))
    (is (seq (:summary guidance)))))

(deftest ^{:stratum 0} a-check-exception-explains-the-next-step-without-returning-the-exception
  (let [{:execution/keys [input opts]} (fixture/context)
        fail! (fn [& _] (throw (ex-info (str (random-uuid)) opts)))
        result (with-redefs [gate/get-gate (constantly {:check fail!})]
                 (plan/preview-gates opts input))
        checks (:opsv/gate-preview result)]
    (is (= opsv/opsv-gate-ids (mapv :gate/id checks)))
    (doseq [{:gate/keys [passed? remediation]} checks]
      (is (false? passed?))
      (is (= :check-error (:reason-code (first remediation))))
      (is (= :check-runtime-policy (:action (first remediation))))
      (is (seq (:summary (first remediation)))))))
