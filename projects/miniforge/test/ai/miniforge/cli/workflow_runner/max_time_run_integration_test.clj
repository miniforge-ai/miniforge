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
(ns ai.miniforge.cli.workflow-runner.max-time-run-integration-test
  "`mf run --max-time` through the spec-run harness: a governed run's
   pipeline gets the flag's limit, and a local run is refused before one
   starts. Here rather than in bases/cli/test because the run takes more
   than 100 ms."
  (:require
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.sandbox :as sandbox]
   [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-with-max-time
  "Run a spec as `mf run --max-time 90m` does, in MODE, with a pipeline
   that records its options. Returns [pipeline-opts thrown]: nil options
   when no pipeline ran."
  [mode]
  (let [pipeline-opts (atom nil)
        {:keys [thrown]} (harness/run-spec! (fn [_workflow _input opts]
                                              (reset! pipeline-opts opts)
                                              {:execution/status :completed})
                                            {#'execution-mode/allowed-mode! (constantly mode)
                                             #'sandbox/infer-repo-url (constantly "https://github.com/o/r.git")}
                                            {:opts {:quiet true :max-time "90m"}})]
    [@pipeline-opts thrown]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-spec-runs-max-time-reaches-its-pipeline-only-when-governed
  (testing "given a governed spec run with --max-time 90m → its pipeline gets 5400 s,
            kept for the runner's own limit, and a 90-minute limit"
    (let [[opts thrown] (run-with-max-time :governed)]
      (is (nil? thrown))
      (is (= 5400 (:max-time-seconds opts)))
      (is (= 5400000 (get-in opts [:run-time-limit :time-limit-ms])))))
  (testing "given a local spec run with --max-time → refused before any pipeline runs"
    (let [[opts thrown] (run-with-max-time :local)]
      (is (nil? opts))
      (is (= (messages/t :run/max-time-governed-only {:value "90m" :mode "local"})
             (:anomaly/message (ex-data thrown)))))))

(comment ::max-time-run-integration-test)
