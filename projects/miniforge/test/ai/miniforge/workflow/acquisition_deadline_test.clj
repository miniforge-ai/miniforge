;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.acquisition-deadline-test
  "A governed run whose deadline passes while its capsule is acquired, run
   through `run-pipeline`: it is returned failed with its timeout (N11
   §2.2), starts no phase, and frees its owner lock. Here, not in the
   workflow component, because a whole run takes over 100 ms."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.workflow.checkpoint-test-support :as checkpoint-test-support]
   [ai.miniforge.workflow.messages :as messages]
   [ai.miniforge.workflow.phase-test-support :as phase-test-support]
   [ai.miniforge.workflow.runner :as runner]
   [ai.miniforge.workflow.runner-environment :as environment]
   [ai.miniforge.workflow.runner-phase-step :as phase-step]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [slingshot.slingshot :refer [throw+]]))

(use-fixtures :each
  phase-test-support/with-workflow-phase-test-support
  checkpoint-test-support/with-temp-checkpoint-root)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private start-ms
  "The epoch millisecond the test clock reads when the run starts."
  1000000)

(defn- ^{:stratum 0} timeout-error [result]
  (some #(when (= :pipeline-timeout (:type %)) %) (:execution/errors result)))

(def ^{:stratum 0} ^:private workflow
  "A governed workflow with a 90-second limit of its own."
  {:workflow/id :acquisition-deadline
   :workflow/version "1.0.0"
   :workflow/config {:max-total-time-seconds 90}
   :workflow/pipeline [{:phase phase-test-support/runner-test-done}]})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-past-the-deadline
  "Run `workflow` governed as RUN-ID, with an acquisition that fails once
   the deadline has passed. PHASE-RAN is set when a phase starts."
  [run-id phase-ran]
  (let [now (atom start-ms)]
    (with-redefs [clock/now-ms (fn [] @now)
                  environment/acquire-execution-environment!
                  (fn [_ _]
                    (reset! now (+ start-ms (* 1000 (get-in workflow [:workflow/config :max-total-time-seconds]))))
                    (throw+ {:anomaly/category :anomalies.executor/acquisition-failed}))
                  phase-step/execute-phase (fn [_ context _ _] (reset! phase-ran true) context)]
      (runner/run-pipeline workflow {:task "x"}
                           {:execution-mode        :governed
                            :workflow-id           run-id
                            :skip-lifecycle-events true}))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-deadline-passed-in-acquisition-fails-the-run-test
  (testing "run-pipeline returns the run failed with its timeout, no phase
            started, and its owner lock free for another run of the id"
    (let [run-id (random-uuid)
          ran    (atom false)
          result (run-past-the-deadline run-id ran)
          error  (timeout-error result)]
      (is (false? @ran))
      (is (= :failed (:execution/status result)))
      (is (= (messages/t :status/pipeline-timeout {:seconds (get-in workflow [:workflow/config :max-total-time-seconds])}) (:message error)))
      (is (= :anomalies.executor/acquisition-failed (get-in error [:data :timeout/cause])))
      (is (= :anomalies.executor/timeout (response/last-anomaly (:execution/response-chain result))))
      (is (= :governed (get-in result [:execution/output :evidence/execution-mode])))
      (is (= {:time-limit-ms 90000 :deadline-ms (+ start-ms 90000)} (:execution/time-limit result)))
      (is (= :failed (:execution/status (run-past-the-deadline run-id ran)))
          "a second run of the id took the lock"))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.acquisition-deadline-test))
