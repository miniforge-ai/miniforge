;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase.repair-observation-test
  (:require [ai.miniforge.phase.interface.gate :as gate]
            [ai.miniforge.phase.repair-observation :as observation]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} assessment-availability-is-separate-from-denial
  (let [unavailable {:semantic/judge-failure true}
        mixed {:code :std/rule :location {:matches [unavailable {:file "a" :line 3}]}}
        failure {:gate :policy-verify :errors [unavailable mixed]}
        phase {:phase/status :failed :phase/gate-failures [failure]}
        row (observation/observation (random-uuid) 1 :verify phase ["a"])]
    (is (gate/gate-failed? phase))
    (is (nil? (gate/unfinished-reason phase)))
    (is (= [(assoc failure :errors [mixed])] (gate/code-failures [failure])))
    (is (= [:denied 1 2 ["std/rule#F1@3"]]
           ((juxt :outcome :reported :unassessed :rules) row)))))

(deftest ^{:stratum 0} skipped-work-is-not-a-completed-repair
  (let [phase {:status :completed :result {:output {:skipped true}}}]
    (is (= :skipped (:outcome (observation/observation (random-uuid) 1 :implement phase []))))))
