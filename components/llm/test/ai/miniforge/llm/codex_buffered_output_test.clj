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
(ns ai.miniforge.llm.codex-buffered-output-test
  "A buffered (non-streaming) Codex call reads its `exec --json` output
   as JSONL events: the answer is the agent's text and the usage is the
   one the turn reports. Read as plain text, the answer was the raw event
   stream and the usage was 0 (#2378)."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [cheshire.core :as json]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} captured-output
  "A buffered `codex exec --json` run's stdout (Codex CLI 0.144.6,
   prompt: Reply with exactly OK), as captured on 2026-12-04."
  (str/join "\n"
            ["{\"type\":\"thread.started\",\"thread_id\":\"01a23f0d-2510-70c1-8d9d-74c4b6102b4f\"}"
             "{\"type\":\"turn.started\"}"
             "{\"type\":\"item.completed\",\"item\":{\"id\":\"item_0\",\"type\":\"agent_message\",\"text\":\"OK\"}}"
             "{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":13856,\"cached_input_tokens\":9856,\"output_tokens\":5,\"reasoning_output_tokens\":0}}"]))

(defn ^{:stratum 0} buffered-codex-response
  "One buffered completion on a Codex client whose CLI prints `out` and
   exits with `exit`."
  [out exit]
  (llm/complete (llm/create-client {:backend :codex
                                    :exec-fn (fn [& _] {:out out :err "" :exit exit})})
                {:prompt "Reply with exactly OK"}))

(defn ^{:stratum 0} event-lines
  "JSONL output for `events`."
  [events]
  (str/join "\n" (map json/generate-string events)))

(deftest ^{:stratum 0} unparseable-buffered-lines-are-reported-test
  (testing "a line the parser cannot read is counted and logged, not dropped"
    (let [[logger entries] (log/collecting-logger)
          out (str/join "\n" [(json/generate-string
                                {:type "item.completed"
                                 :item {:id "item_0" :type "agent_message" :text "OK"}})
                               "warning: not json {"
                               (json/generate-string
                                {:type "turn.completed"
                                 :usage {:input_tokens 10 :output_tokens 2}})])
          resp (llm/complete (llm/create-client {:backend :codex
                                                 :logger logger
                                                 :exec-fn (fn [& _] {:out out :err "" :exit 0})})
                             {:prompt "Reply with exactly OK"})]
      (is (= "OK" (:content resp)))
      (is (= 1 (get-in resp [:stream-parse-anomalies :count])))
      (is (= 1 (count (filter #(= :agent/stream-parse-anomalies (:log/event %)) @entries)))))))

(deftest ^{:stratum 0} a-blank-failed-call-without-stderr-is-an-error-test
  (testing "a non-zero exit with no output and no :err is an error response, not a throw"
    (let [resp (llm/complete (llm/create-client {:backend :codex
                                                 :exec-fn (fn [& _] {:out "" :exit 1})})
                             {:prompt "Reply with exactly OK"})]
      (is (false? (:success resp)))
      (is (= "cli_error" (get-in resp [:error :type])))
      (is (= 1 (:exit-code resp))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} buffered-output-is-read-as-events-test
  (testing "the answer and the reported usage, not the event stream"
    (let [resp (buffered-codex-response captured-output 0)]
      (is (:success resp))
      (is (= "OK" (:content resp)))
      (is (= (+ 13856 5) (:tokens resp)))
      (is (= 13856 (get-in resp [:usage :input-tokens]))))))

(deftest ^{:stratum 1} buffered-tool-items-are-tools-called-test
  (testing "a native tool item counts as a tool call, not as answer text"
    (let [out (str/join "\n" (map json/generate-string
                                  [{:type "item.completed"
                                    :item {:id "item_0" :type "command_execution"
                                           :command "bash -lc ls" :aggregated_output "a\n"
                                           :exit_code 0 :status "completed"}}
                                   {:type "item.completed"
                                    :item {:id "item_1" :type "agent_message" :text "Listed."}}
                                   {:type "turn.completed"
                                    :usage {:input_tokens 10 :output_tokens 2}}]))
          resp (buffered-codex-response out 0)]
      (is (= "Listed." (:content resp)))
      (is (= ["command_execution"] (:tools-called resp))))))

(deftest ^{:stratum 1} a-failed-buffered-turn-is-an-error-test
  (testing "a failed turn's message is the error"
    (let [out (str/join "\n" (map json/generate-string
                                  [{:type "turn.failed" :error {:message "quota exceeded"}}]))
          resp (buffered-codex-response out 1)]
      (is (false? (:success resp)))
      (is (str/includes? (get-in resp [:error :message]) "quota exceeded"))))
  (testing "no answer at all is the empty-output error, with the raw output kept"
    (let [resp (buffered-codex-response "{\"type\":\"turn.started\"}" 0)]
      (is (false? (:success resp)))
      (is (= "{\"type\":\"turn.started\"}" (get-in resp [:error :stdout]))))))

(deftest ^{:stratum 1} buffered-turn-metadata-is-kept-test
  (testing "the stop reason and turn count survive, so a truncated turn reads as truncated"
    (let [resp (buffered-codex-response
                (event-lines [{:type "item.completed"
                               :item {:id "item_0" :type "agent_message" :text "Partial."}}
                              {:type "turn.completed" :finish_reason "length"
                               :usage {:input_tokens 10 :output_tokens 2}}])
                0)]
      (is (= "max_tokens" (:stop-reason resp)))
      (is (= 1 (:num-turns resp)))
      (is (not (contains? resp :usage-unavailable?)) "both counts reported"))))

(deftest ^{:stratum 1} an-error-notification-stays-out-of-the-answer-test
  (testing "a top-level error followed by an answer leaves the answer intact"
    (let [resp (buffered-codex-response
                (event-lines [{:type "error" :message "stream disconnected; retrying"}
                              {:type "item.completed"
                               :item {:id "item_0" :type "agent_message" :text "{:ok true}"}}
                              {:type "turn.completed"
                               :usage {:input_tokens 10 :output_tokens 2}}])
                0)]
      (is (:success resp))
      (is (= "{:ok true}" (:content resp)))))
  (testing "an error with no answer is an error, even on exit 0"
    (let [resp (buffered-codex-response
                (event-lines [{:type "turn.failed" :error {:message "quota exceeded"}}]) 0)]
      (is (false? (:success resp)))
      (is (str/includes? (get-in resp [:error :message]) "quota exceeded")))))

(deftest ^{:stratum 1} missing-usage-counts-do-not-throw-test
  (testing "a nil count is dropped; usage without both counts is marked incomplete"
    (let [resp (buffered-codex-response
                (event-lines [{:type "item.completed"
                               :item {:id "item_0" :type "agent_message" :text "OK"}}
                              {:type "turn.completed"
                               :usage {:input_tokens nil :output_tokens 5}}])
                0)]
      (is (:success resp))
      (is (= 5 (:tokens resp)))
      (is (true? (:usage-unavailable? resp)))))
  (testing "no turn.completed at all: the usage is unknown"
    (let [resp (buffered-codex-response
                (event-lines [{:type "item.completed"
                               :item {:id "item_0" :type "agent_message" :text "OK"}}])
                0)]
      (is (true? (:usage-unavailable? resp))))))
