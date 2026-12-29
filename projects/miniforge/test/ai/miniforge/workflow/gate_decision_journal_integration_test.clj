;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.gate-decision-journal-integration-test
  "A gated phase on a current-profile stream, whose journal writes files in a
   temporary directory: a pending interrupt refuses the gate decision before
   the journal is reached."
  (:require [ai.miniforge.workflow.gate-decision-test-support :as support]
            [ai.miniforge.workflow.phase-event-test-support :as journal]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verify-pending-interrupt-refuses [stream _options]
  (let [step! (partial support/execute (support/interceptor [:review-approved]) (support/context stream) false)
        [step-result interrupted?] (support/step-and-flag (partial support/interrupt-then step!))]
    (is interrupted?)
    (is (empty? (support/decisions stream)) "nothing reaches the journal")
    (is (= :interrupted (:gate/publication-reason (support/refusal-data step-result))))
    (support/assert-refused step-result "pending interrupt on a current journal")))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} pending-interrupt-refuses-before-a-current-journal-test
  (journal/with-stream verify-pending-interrupt-refuses))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.gate-decision-journal-integration-test))
