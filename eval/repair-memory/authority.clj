;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns authority
  (:require [ai.miniforge.effect-transaction.fixtures :as fixture]
            [ai.miniforge.effect-transaction.interface :as fx]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase.interface.repair-memory :as memory]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is run-tests]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-recalled-success-cannot-settle-a-write
  (fs/with-temp-dir [root {}]
    (let [dir (str root)
          {g :grant t :transaction} (fixture/merge-case! dir)
          _ (fx/commit! dir t g fixture/no-usage fixture/now
                        (partial fixture/throw-exception! "outcome unknown"))
          before (fx/read-record dir (:effect/id t))
          revoked (grant/revoke g :revocation/operator fixture/later)
          ctx {:execution/id (random-uuid) :execution/origin-id (random-uuid)
               :execution/mode :local :execution/workflow-id :factory
               :execution/current-phase :implement
               :execution/opts {:repair-memory/read? (constantly true)}}
          success {:status :completed}
          injected (assoc success :grant g :effect/state :settled :effect/matched? true)
          recorded (memory/record-result ctx :implement injected)]
      (is (= :unknown-outcome (:effect/state before)))
      (is (= recorded (memory/record-result ctx :implement success)))
      (is (= :completed (-> recorded memory/recent first :outcome)))
      (is (not (grant/valid? (first (memory/recent recorded)))))
      (is (not (grant/active? revoked fixture/later (constantly revoked))))
      (is (= before (fx/read-record dir (:effect/id t))))
      (let [calls (atom 0)
            probe (fn [_] (swap! calls inc) (fixture/probe-answer {:pr/state "OPEN"} false))
            settled (fx/reconcile! dir before probe fixture/later)]
        (is (= 1 @calls))
        (is (= :reconciled (:effect/state settled)))
        (is (false? (:effect/matched? settled)))))))

(let [{:keys [fail error]} (run-tests 'authority)]
  (when (pos? (+ fail error)) (System/exit 1)))
