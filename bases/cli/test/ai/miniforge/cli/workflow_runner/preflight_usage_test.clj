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

(def ^{:stratum 0} priced-model
  "A Codex model in the cost table."
  "gpt-5.4")

(defn ^{:stratum 0} ledger-totals
  "The totals of a ledger that recorded only `response`."
  [response]
  (let [ledger (llm/create-usage-ledger)]
    (llm/record-usage! ledger response)
    (llm/usage-totals ledger)))

(defn ^{:stratum 0} codex-lines
  "A Codex preflight run's JSONL output: the answer, then `turn-usage`."
  [turn-usage]
  (mapv json/generate-string
        [{:type "item.completed" :item {:id "item_0" :type "agent_message" :text "{\"ok\":true}"}}
         {:type "turn.completed" :usage turn-usage}]))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} probe-tokens
  "`probe-usage`'s input and output tokens together."
  (+ (:input_tokens probe-usage) (:output_tokens probe-usage)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} preflight-usage-reads-each-backend-test
  (testing "Codex: the turn.completed usage"
    (is (= {:tokens probe-tokens :usage {:input-tokens 13600 :output-tokens 89}}
           (support/preflight-usage (get llm/backends :codex)
                                    (str/join "\n" (codex-lines probe-usage)) nil))))
  (testing "Codex on a priced model: the cost-table estimate, as for any other call"
    (let [usage {:input-tokens 13600 :output-tokens 89}
          resp (support/preflight-usage (get llm/backends :codex)
                                        (str/join "\n" (codex-lines probe-usage)) priced-model)]
      (is (= (llm/known-cost-estimate usage priced-model) (:cost-usd resp)))
      (is (pos? (:cost-usd resp)))))
  (testing "Claude: the JSON result's usage and cost"
    (is (= {:tokens 120 :cost-usd 0.004 :usage {:input-tokens 100 :output-tokens 20}}
           (support/preflight-usage
            (get llm/backends :claude)
            (json/generate-string {:type "result" :result "{\"ok\":true}"
                                   :usage {:input_tokens 100 :output_tokens 20}
                                   :total_cost_usd 0.004})
            nil))))
  (testing "Claude reading only its cache, with no cost: the cost is unknown, not $0"
    (let [resp (support/preflight-usage
                (get llm/backends :claude)
                (json/generate-string {:type "result" :result "{\"ok\":true}"
                                       :usage {:input_tokens 0 :output_tokens 0
                                               :cache_read_input_tokens 5000}})
                nil)]
      (is (= 5000 (get-in resp [:usage :cache-read-input-tokens])))
      (is (true? (:cost-unavailable? (ledger-totals resp))))))
  (testing "output with no usage: the probe ran, its usage is unknown"
    (is (= {:usage-unavailable? true}
           (support/preflight-usage (get llm/backends :codex) "{\"ok\":true}" nil))))
  (testing "a turn.completed with nil counts does not throw; its usage is unknown"
    (is (= {:usage-unavailable? true}
           (support/preflight-usage (get llm/backends :codex)
                                    (str/join "\n" (codex-lines {:input_tokens nil :output_tokens nil}))
                                    nil))))
  (testing "one count missing: the other is a lower bound"
    (is (= {:tokens 89 :usage {:output-tokens 89} :usage-unavailable? true}
           (support/preflight-usage (get llm/backends :codex)
                                    (str/join "\n" (codex-lines {:output_tokens 89}))
                                    nil))))
  (testing "blank output (a timeout, or a probe that printed nothing): unknown, not zero"
    (let [resp (support/preflight-usage (get llm/backends :codex) "" nil)]
      (is (= {:usage-unavailable? true} resp))
      (is (true? (:tokens-unavailable? (ledger-totals resp)))))))

(deftest ^{:stratum 2} the-generic-preflight-records-into-the-run-ledger-test
  (let [ledger (llm/create-usage-ledger)
        client (llm/create-client {:backend :codex :usage-ledger ledger})]
    (with-redefs [process/run-cli-command
                  (fn [_cmd _timeout-ms & _]
                    {:out (str/join "\n" (codex-lines probe-usage)) :err "" :exit 0})]
      (let [resp (#'probe/run-generic-backend-preflight client "/usr/local/bin/codex" "/tmp/wt")]
        (is (support/response-succeeded? resp))))
    (is (= {:calls 1 :tokens probe-tokens} (select-keys (llm/usage-totals ledger) [:calls :tokens])))))
