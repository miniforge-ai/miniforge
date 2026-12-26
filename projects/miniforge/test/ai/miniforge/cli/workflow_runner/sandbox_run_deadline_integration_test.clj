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
  "`mf run --sandbox` through the spec-run harness: the capsule and the run
   get the same deadline. Here rather than in bases/cli/test because the
   run takes more than 100 ms."
  (:require
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.sandbox :as sut]
   [ai.miniforge.cli.workflow-runner.setup :as setup]
   [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.dag-executor.interface :as dag]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private start-ms
  "The epoch millisecond the test clock reads when a run starts."
  1000000)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-sandbox-capsule-and-its-run-share-the-deadline
  (testing "given `mf run --sandbox` run governed or local → governed gives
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
