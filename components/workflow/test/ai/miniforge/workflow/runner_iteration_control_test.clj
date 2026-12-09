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
(ns ai.miniforge.workflow.runner-iteration-control-test
  "Operator control around the runner's phase step: a run paused and then
   cancelled must leave the pause wait and take the stop path, the
   phase's LLM calls see a cancel made while it runs, and a cancel made
   during the boundary persist is not overtaken by the rate-limit check."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   [ai.miniforge.workflow.checkpoint-test-support :as checkpoint-test-support]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.workflow.context :as ctx]
   [ai.miniforge.workflow.execution :as execution]
   [ai.miniforge.workflow.monitoring :as monitoring]
   [ai.miniforge.workflow.phase-test-support :as phase-test-support]
   [ai.miniforge.workflow.runner :as runner]
   [ai.miniforge.workflow.runner-defaults :as defaults]
   [ai.miniforge.workflow.runner-environment :as environment]
   [ai.miniforge.workflow.runner-events :as events]
   [ai.miniforge.workflow.runner-phase-step :as phase-step]))

(use-fixtures :each
  phase-test-support/with-workflow-phase-test-support
  checkpoint-test-support/with-temp-checkpoint-root)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private stop-wait-ms
  "Bound on how long the test waits for the iteration to return after the
   stop. Many poll intervals, so only a wait that ignores :stopped misses it."
  5000)

(defn- ^{:stratum 0} paused-control-state
  []
  (atom {:paused true :stopped false :adjustments {}}))

(defn- ^{:stratum 0} test-context
  []
  (ctx/create-context {:workflow/id :test
                       :workflow/version "1.0.0"
                       :workflow/pipeline [{:phase phase-test-support/runner-test-done}]}
                      {:task "Test"}
                      {}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} paused-then-stopped-iteration-takes-stop-path-test
  (testing "a stop issued during a pause ends the wait without a resume"
    (with-redefs [defaults/pause-poll-interval-ms (constantly 10)]
      (let [control-state (paused-control-state)
            iteration (future
                        (runner/execute-single-iteration
                         [] (test-context) {} 1 control-state))]
        (try
          ;; Let the iteration enter the pause wait before the stop lands.
          (Thread/sleep 100)
          (is (not (realized? iteration)) "the pause holds the iteration")
          (swap! control-state assoc :stopped true)
          (let [result (deref iteration stop-wait-ms ::still-waiting)]
            (is (not= ::still-waiting result)
                "the wait ends on :stopped while :paused is still true")
            (when (map? result)
              (is (= :cancelled (:execution/status result)))
              (is (some #(= :dashboard-stop (:type %))
                        (:execution/errors result)))))
          (finally
            ;; Release a wait that ignored :stopped so no thread outlives the test.
            (swap! control-state assoc :paused false)
            (deref iteration stop-wait-ms nil)))))))

(deftest ^{:stratum 1} phase-llm-calls-see-the-runs-cancel-test
  (testing "the phase step runs under a cancel check that turns true when
            the run is cancelled mid-phase"
    (let [control-state (atom {:paused false :stopped false :adjustments {}})
          seen          (atom [])]
      (with-redefs [monitoring/check-workflow-supervision (constantly {:status :ok})
                    llm/call-with-cancel-signal (fn [cancelled? f]
                                                  (swap! seen conj (cancelled?))
                                                  (let [result (f)]
                                                    (swap! seen conj (cancelled?))
                                                    result))
                    phase-step/execute-phase (fn [_ context _ _control-state]
                                               (swap! control-state assoc :stopped true)
                                               context)]
        (runner/execute-single-iteration [] (test-context) {} 1 control-state)
        (is (= [false true] @seen)
            "false while the run is live, true once it is cancelled")))))

(deftest ^{:stratum 1} stop-during-the-boundary-persist-cancels-the-run-test
  (testing "a cancel made while the boundary persist runs ends the run
            :cancelled, though the phase that ran reported a rate limit"
    (let [control-state (atom {:paused false :stopped false :adjustments {}})
          context       (test-context)
          ran           (:execution/current-phase context)
          stepped       (assoc-in context [:execution/phase-results ran :error :message]
                                  "HTTP 429 rate limit")]
      (with-redefs [monitoring/check-workflow-supervision (constantly {:status :ok})
                    execution/execute-phase-step (constantly stepped)
                    environment/persist-workspace-at-phase-boundary!
                    (fn [_ _] (swap! control-state assoc :stopped true) nil)
                    events/check-backend-health-at-boundary! (constantly nil)]
        (let [result (runner/execute-single-iteration [] context {} 1 control-state)]
          (is (some? ran))
          (is (= :cancelled (:execution/status result)))
          (is (not-any? #(= :rate-limited (:type %)) (:execution/errors result))))))))
