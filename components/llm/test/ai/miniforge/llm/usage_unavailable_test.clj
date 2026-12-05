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
(ns ai.miniforge.llm.usage-unavailable-test
  "A streaming call whose CLI wrote output but reported no usage says so
   with :usage-unavailable?, so its :tokens is not read as a measured zero.
   Codex reports usage only when a turn completes; a cancelled or cut turn
   has none (#2378)."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [cheshire.core :as json]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.protocols.impl.llm-client :as llm-client]
   [ai.miniforge.llm.protocols.records.llm-client :as records]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cut-turn-events
  "A `codex exec` turn killed before it completed: no turn.completed."
  [{:type "thread.started" :thread_id "0199a213-81c0-7800-8aa1-bbab2a035a53"}
   {:type "item.completed"
    :item {:id "item_0" :type "agent_message" :text "Running it now."}}
   {:type "item.started"
    :item {:id "item_1" :type "command_execution" :command "python3 slow_task.py"
           :aggregated_output "" :exit_code nil :status "in_progress"}}])

(def ^{:stratum 0} killed-exit
  "The exit code of a CLI the client killed (SIGTERM, 128 + 15)."
  143)

(defn ^{:stratum 0} streamed-codex-response
  "Run a Codex client whose CLI writes `events`, then exits with `exit`.
   `:out` holds what the CLI wrote, as the real stream executor returns."
  [events exit]
  (let [lines (map json/generate-string events)
        client (records/create-client
                {:backend :codex
                 :stream-exec-fn (fn [_cmd on-line _opts]
                                   (run! on-line lines)
                                   {:out (str/join "\n" lines) :err "" :exit exit})})]
    (llm/complete-stream client {:prompt "Run it."} (fn [_] nil))))

(defn ^{:stratum 0} streamed-claude-response
  "Run a Claude client whose CLI writes `lines`, then exits with `exit`."
  [lines exit]
  (let [client (records/create-client
                {:backend :claude
                 :model "claude-sonnet-4-6"
                 :stream-exec-fn (fn [_cmd on-line _opts]
                                   (run! on-line lines)
                                   {:out (str/join "\n" lines) :err "" :exit exit})})]
    (llm/complete-stream client {:prompt "Answer."} (fn [_] nil))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} completed-turn-events
  "The same turn, completed with its usage."
  (conj (pop cut-turn-events)
        {:type "turn.completed" :usage {:input_tokens 100 :output_tokens 20}}))

(deftest ^{:stratum 1} a-cut-turn-reports-its-usage-unavailable-test
  (testing "output but no usage: the call ran, its consumption is unknown"
    (let [resp (streamed-codex-response cut-turn-events killed-exit)]
      (is (false? (:success resp)))
      (is (true? (:usage-unavailable? resp)))
      (is (not (contains? resp :tokens)) "no made-up token count"))))

(deftest ^{:stratum 1} a-cli-that-wrote-nothing-carries-no-mark-test
  (testing "no output at all: nothing ran far enough to consume tokens"
    (let [resp (streamed-codex-response [] 1)]
      (is (not (contains? resp :usage-unavailable?))))))

(deftest ^{:stratum 1} the-empty-stream-fallback-keeps-the-mark-test
  (testing "output with no content or usage falls back to a buffered call;
            its count is a lower bound of the call's consumption"
    (let [started [(json/generate-string (first cut-turn-events))]
          ;; The buffered retry is JSONL and reports its usage in full, so
          ;; the mark comes from the empty first invocation.
          retried (str/join "\n" (map json/generate-string
                                      [{:type "item.completed"
                                        :item {:id "item_0" :type "agent_message"
                                               :text "fallback answer"}}
                                       {:type "turn.completed"
                                        :usage {:input_tokens 30 :output_tokens 5}}]))
          client (records/create-client
                  {:backend :codex
                   :stream-exec-fn (fn [_cmd on-line _opts]
                                     (run! on-line started)
                                     {:out (str/join "\n" started) :err "" :exit 0})
                   :exec-fn (fn
                              ([_cmd] {:out retried :err "" :exit 0})
                              ([_cmd _opts] {:out retried :err "" :exit 0}))})
          resp (llm/complete-stream client {:prompt "Run it."} (fn [_] nil))]
      (is (:success resp))
      (is (= "fallback answer" (:content resp)))
      (is (true? (:usage-unavailable? resp))))))

(deftest ^{:stratum 1} usage-without-a-complete-final-total-is-marked-test
  (testing "Claude cut before its result frame: per-message tokens are a lower bound, no cost estimate"
    (let [resp (streamed-claude-response
                [(json/generate-string {:type "assistant"
                                        :message {:id "msg_1"
                                                  :content [{:type "text" :text "Working"}]
                                                  :usage {:input_tokens 1000 :output_tokens 40}}})]
                killed-exit)]
      (is (true? (:usage-unavailable? resp)))
      (is (pos? (:tokens resp)))
      (is (not (contains? resp :cost-usd)))))
  (testing "Codex turn.completed missing a count: marked"
    (let [resp (streamed-codex-response (conj (pop cut-turn-events)
                                              {:type "turn.completed"
                                               :usage {:output_tokens 20}})
                                        0)]
      (is (true? (:usage-unavailable? resp)))))
  (testing "Claude's result frame with a complete usage: no mark"
    (let [resp (streamed-claude-response
                [(json/generate-string {:type "result" :result "done" :total_cost_usd 0.42
                                        :usage {:input_tokens 1000 :output_tokens 40}})]
                0)]
      (is (not (contains? resp :usage-unavailable?)))
      (is (= 0.42 (:cost-usd resp))))))

(deftest ^{:stratum 1} a-reported-cost-without-usage-stays-exact-test
  (testing "Claude reports total_cost_usd with no usage: tokens unknown, cost known"
    (let [resp (streamed-claude-response
                [(json/generate-string {:type "result" :result "done" :total_cost_usd 0.42})]
                0)]
      (is (true? (:usage-unavailable? resp)))
      (is (= 0.42 (:cost-usd resp))))))

(deftest ^{:stratum 1} the-empty-stream-fallback-adds-the-first-reported-cost-test
  (let [empty-result [(json/generate-string {:type "result" :subtype "success"
                                             :result "" :total_cost_usd 0.02})]
        priced-retry {:success true :content "retried" :tokens 10 :cost-usd 0.01
                      :usage {:input-tokens 7 :output-tokens 3}}]
    (testing "both invocations reported a cost: the sum is exact"
      (let [resp (with-redefs [llm-client/complete-impl (fn [_ _] priced-retry)]
                   (streamed-claude-response empty-result 0))]
        (is (< (Math/abs (- 0.03 (:cost-usd resp))) 1e-9))
        (is (true? (:usage-unavailable? resp)))
        (is (not (contains? resp :cost-unavailable?)))
        (is (not (contains? resp :usage-ledger/recorded?))
            "a client without a ledger returns no ledger mark either")))
    (testing "the retry reported no cost: the first one's is kept, as a lower bound"
      (let [resp (with-redefs [llm-client/complete-impl
                               (fn [_ _] (dissoc priced-retry :cost-usd))]
                   (streamed-claude-response empty-result 0))]
        (is (= 0.02 (:cost-usd resp)))
        (is (true? (:cost-unavailable? resp)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-completed-turn-carries-no-mark-test
  (testing "usage reported: measured, no mark"
    (let [resp (streamed-codex-response completed-turn-events 0)]
      (is (:success resp))
      (is (= 120 (:tokens resp)))
      (is (not (contains? resp :usage-unavailable?))))))
