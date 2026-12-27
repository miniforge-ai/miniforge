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
(ns ai.miniforge.workflow.context-test
  "Tests for execution-context construction."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.workflow.checkpoint-store-records :as records]
   [ai.miniforge.workflow.context :as context]))

;------------------------------------------------------------------------------ Layer 0

;; Passthrough options
(deftest ^{:stratum 0} correlation-id-is-a-passthrough-option-test
  (testing ":workflow-run/correlation-id is copied from opts onto the context so
            run-chain's threaded id reaches the lifecycle events"
    (is (some #{:workflow-run/correlation-id}
              context/execution-passthrough-option-keys)
        "registered as a passthrough key")
    (let [selected (#'context/passthrough-option-values
                    {:workflow-run/correlation-id :corr
                     :llm-backend :claude
                     :not-a-passthrough-key :dropped})]
      (is (= :corr (:workflow-run/correlation-id selected))
          "carried through")
      (is (not (contains? selected :not-a-passthrough-key))
          "non-passthrough keys are dropped"))))

(deftest ^{:stratum 0} judge-verdicts-belong-to-one-run-test
  (let [workflow {:workflow/id :verdicts :workflow/version "1.0.0"
                  :workflow/pipeline [{:phase :plan :on-success :done} {:phase :done :terminal? true}]}
        started  (context/create-context workflow {} {})
        snapshot (records/build-machine-snapshot started)
        restored (context/restore-context workflow {} snapshot {} {})]
    (testing "given a new run and a resumed one → each starts with its own empty store of verdicts"
      (is (= [{} {}] (mapv (comp deref :execution/judge-verdicts) [started restored])))
      (is (not (identical? (:execution/judge-verdicts started) (:execution/judge-verdicts restored)))))
    (testing "given a checkpoint of the run → the store is not in it"
      (is (not (contains? snapshot :execution/judge-verdicts))))))
