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
(ns ai.miniforge.cli.workflow-runner.preflight-usage-test
  "The backend preflight is a real model call: the run's usage ledger
   counts what it reports, or marks it unknown (#2378)."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [cheshire.core :as json]
   [ai.miniforge.cli.workflow-runner.preflight-probe :as probe]
   [ai.miniforge.cli.workflow-runner.preflight-support :as support]
   [ai.miniforge.cli.workflow-runner.process :as process]
   [ai.miniforge.llm.interface :as llm]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} probe-usage
  "The usage a Codex preflight turn reports; arbitrary but distinct."
  {:input_tokens 13600 :output_tokens 89})

(defn ^{:stratum 0} codex-lines
  "A Codex preflight run's JSONL output: the answer, then `turn-usage`."
  [turn-usage]
  (mapv json/generate-string
        [{:type "item.completed" :item {:id "item_0" :type "agent_message" :text "{\"ok\":true}"}}
         {:type "turn.completed" :usage turn-usage}]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} preflight-usage-reads-each-backend-test
  (testing "Codex: the turn.completed usage"
    (is (= {:tokens 13689}
           (support/preflight-usage (get llm/backends :codex)
                                    (str/join "\n" (codex-lines probe-usage)) false))))
  (testing "Claude: the JSON result's usage and cost"
    (is (= {:tokens 120 :cost-usd 0.004}
           (support/preflight-usage
            (get llm/backends :claude)
            (json/generate-string {:type "result" :result "{\"ok\":true}"
                                   :usage {:input_tokens 100 :output_tokens 20}
                                   :total_cost_usd 0.004})
            false))))
  (testing "output with no usage: the probe ran, its usage is unknown"
    (is (= {:usage-unavailable? true}
           (support/preflight-usage (get llm/backends :codex) "{\"ok\":true}" false))))
  (testing "a turn.completed with nil counts does not throw; its usage is unknown"
    (is (= {:usage-unavailable? true}
           (support/preflight-usage (get llm/backends :codex)
                                    (str/join "\n" (codex-lines {:input_tokens nil :output_tokens nil}))
                                    false))))
  (testing "one count missing: the other is a lower bound"
    (is (= {:tokens 89 :usage-unavailable? true}
           (support/preflight-usage (get llm/backends :codex)
                                    (str/join "\n" (codex-lines {:output_tokens 89}))
                                    false))))
  (testing "a timed-out probe: unknown even with blank output"
    (is (= {:usage-unavailable? true}
           (support/preflight-usage (get llm/backends :codex) "" true))))
  (testing "a probe that finished with no output: nothing to count"
    (is (= {} (support/preflight-usage (get llm/backends :codex) "" false)))))

(deftest ^{:stratum 1} the-generic-preflight-records-into-the-run-ledger-test
  (let [ledger (llm/create-usage-ledger)
        client (llm/create-client {:backend :codex :usage-ledger ledger})]
    (with-redefs [process/run-cli-command
                  (fn [_cmd _timeout-ms & _]
                    {:out (str/join "\n" (codex-lines probe-usage)) :err "" :exit 0})]
      (let [resp (#'probe/run-generic-backend-preflight client "/usr/local/bin/codex" "/tmp/wt")]
        (is (support/response-succeeded? resp))))
    (is (= {:calls 1 :tokens 13689} (select-keys (llm/usage-totals ledger) [:calls :tokens])))))
