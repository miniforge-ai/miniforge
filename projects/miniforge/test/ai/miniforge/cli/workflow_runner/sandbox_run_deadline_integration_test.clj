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
(ns ai.miniforge.cli.workflow-runner.sandbox-run-deadline-integration-test
  "A sandboxed spec run through the spec-run harness: the capsule and the run
   get the same deadline. Here rather than in bases/cli/test because the
   run takes more than 100 ms."
  (:require
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.sandbox :as sut]
   [ai.miniforge.cli.workflow-runner.setup :as setup]
   [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.interface :as workflow]
   [ai.miniforge.workflow.messages :as messages]
   [ai.miniforge.workflow.runner-outcome :as outcome]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private start-ms
  "The epoch millisecond the test clock reads when a run starts."
  1000000)

(def ^{:stratum 0} ^:private setup-ms
  "How long the capsule's setup takes on the test clock: 30 s."
  30000)

(def ^{:stratum 0} ^:private max-time-seconds
  "The --max-time the operator gives, 2m, in seconds."
  120)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-sandbox-capsule-and-its-run-share-the-deadline
  (testing "given a sandboxed spec run, governed or local → governed gives
            its capsule and run-pipeline the deadline it computes, local
            gives neither one"
    (doseq [[mode expected] [[:governed (+ start-ms 90000)] [:local nil]]]
      (let [seen (atom {})
            run  (harness/run-spec!
                  (fn [_ _ opts]
                    (swap! seen assoc :pipeline (get-in opts [:run-time-limit :deadline-ms]))
                    {:execution/status :completed})
                  {#'execution-mode/allowed-mode!   (constantly mode)
                   #'clock/now-ms                   (constantly start-ms)
                   #'setup/load-or-create-workflow  (fn [& _] {:workflow/id :quick-fix
                                                               :workflow/config {:max-total-time-seconds 90}})
                   #'sut/infer-repo-url             (constantly "https://github.com/o/r.git")
                   #'dag/prepare-runtime-executor!  (fn [_] (dag/ok {:executor :executor}))
                   #'dag/acquire-environment!       (fn [_ _ env-config]
                                                      (swap! seen assoc :capsule (:deadline-ms env-config))
                                                      (dag/ok {:environment-id "env-1"}))
                   #'dag/release-environment!       (constantly (dag/ok {}))}
                  {:opts {:quiet true :sandbox true}})]
        (is (nil? (:thrown run)) (str mode))
        (is (= {:capsule expected :pipeline expected} @seen) (str mode))))))

(deftest ^{:stratum 1} test-a-sandbox-runs-timeout-counts-from-the-runs-start
  (testing "given a sandboxed spec run with `--max-time 2m` whose capsule setup takes 30 s → the
            runner's limit and its timeout message read 2 minutes, not 2 minutes less the setup"
    (let [now  (atom start-ms)
          seen (atom nil)
          run  (harness/run-spec!
                (fn [wf _ opts]
                  (reset! seen (:run-time-limit (workflow/with-run-time-limit wf opts)))
                  {:execution/status :completed})
                {#'execution-mode/allowed-mode!   (constantly :governed)
                 #'clock/now-ms                   (fn [] @now)
                 #'setup/load-or-create-workflow  (fn [& _] {:workflow/id :quick-fix})
                 #'sut/infer-repo-url             (constantly "https://github.com/o/r.git")
                 #'dag/prepare-runtime-executor!  (fn [_] (dag/ok {:executor :executor}))
                 #'dag/acquire-environment!       (fn [_ _ _]
                                                    (swap! now + setup-ms)
                                                    (dag/ok {:environment-id "env-1"}))
                 #'dag/release-environment!       (constantly (dag/ok {}))}
                {:opts {:quiet true :sandbox true :max-time "2m"}})
          limit-ms (* 1000 max-time-seconds)]
      (is (nil? (:thrown run)))
      (is (= {:time-limit-ms limit-ms :deadline-ms (+ start-ms limit-ms)} @seen))
      (is (= (messages/t :status/pipeline-timeout {:seconds max-time-seconds})
             (:anomaly/message (outcome/timeout-anomaly @seen {})))))))
