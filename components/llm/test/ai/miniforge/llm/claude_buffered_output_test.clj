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
(ns ai.miniforge.llm.claude-buffered-output-test
  "A buffered (no `on-chunk`) Claude call runs with `--output-format json`
   and reads the run's result object. As plain text, a run cut at
   --max-turns was an ordinary CLI error with no stop reason, so
   `llm/max-turns-cut?` was false for it."
  (:require
   [clojure.test :refer [deftest testing is]]
   [cheshire.core :as json]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cut-frame
  "The result object Claude Code 2.1.339 wrote for `-p --output-format json
   --max-turns 1` when the model's first turn called a tool (exit 1),
   captured against a local stub of the Messages API on 2026-12-08, with
   the fields the client does not read left out. It has no `result`."
  {:type "result" :subtype "error_max_turns" :is_error true
   :stop_reason "tool_use" :terminal_reason "max_turns" :num_turns 2
   :errors ["Reached maximum number of turns (1)"]
   :session_id "4ccbed13-3605-40f1-bbd2-95e007a31858"
   :total_cost_usd 0.000138
   :usage {:input_tokens 11 :output_tokens 7
           :cache_creation_input_tokens 0 :cache_read_input_tokens 0}})

(def ^{:stratum 0} answer-frame
  "The result object of the same CLI and stub for a run that answered
   (exit 0)."
  {:type "result" :subtype "success" :is_error false
   :stop_reason "end_turn" :terminal_reason "completed" :num_turns 1
   :result "Hello from fake"
   :total_cost_usd 0.000138
   :usage {:input_tokens 11 :output_tokens 7
           :cache_creation_input_tokens 0 :cache_read_input_tokens 0}})

(defn ^{:stratum 0} buffered-claude-chat
  "`llm/chat`, with no `on-chunk`, on a Claude client whose CLI prints
   `frame` and exits with `exit`. Returns the response and the command the
   client ran."
  [frame exit]
  (let [cmd (atom nil)
        client (llm/create-client {:backend :claude
                                   :exec-fn (fn [c & _]
                                              (reset! cmd c)
                                              {:out (json/generate-string frame)
                                               :err "" :exit exit})})]
    {:response (llm/chat client "Reply" {:max-turns 1})
     :cmd @cmd}))

(defn ^{:stratum 0} frame-tokens
  "The tokens a result object's usage reports."
  [{{:keys [input_tokens output_tokens]} :usage}]
  (+ input_tokens output_tokens))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} buffered-call-asks-for-the-result-object-test
  (testing "given a call with no on-chunk → the CLI writes its result object, not plain text"
    (let [{:keys [cmd]} (buffered-claude-chat answer-frame 0)]
      (is (= ["--output-format" "json"]
             (->> cmd (drop-while #(not= "--output-format" %)) (take 2))))
      (is (not-any? #{"stream-json" "--verbose"} cmd)))))

(deftest ^{:stratum 1} buffered-max-turns-cut-is-a-cut-test
  (testing "given a run cut at --max-turns → a cut, with its turn count"
    (let [{resp :response} (buffered-claude-chat cut-frame 1)]
      (is (llm/max-turns-cut? resp))
      (is (not (llm/success? resp)))
      (is (= "max_turns" (:stop-reason resp)))
      (is (= (:num_turns cut-frame) (:num-turns resp)))
      (is (= (first (:errors cut-frame)) (get-in resp [:error :message]))
          "the result's errors, not the raw object, are the message")
      (is (= (frame-tokens cut-frame) (:tokens resp))))))

(deftest ^{:stratum 1} buffered-answer-is-the-result-text-test
  (testing "given a run that answered → the result text, with the run's usage, cost and stop reason"
    (let [{resp :response} (buffered-claude-chat answer-frame 0)]
      (is (llm/success? resp))
      (is (= (:result answer-frame) (:content resp)))
      (is (= (:stop_reason answer-frame) (:stop-reason resp)))
      (is (= (:num_turns answer-frame) (:num-turns resp)))
      (is (= (frame-tokens answer-frame) (:tokens resp)))
      (is (= (:total_cost_usd answer-frame) (:cost-usd resp)))
      (is (not (llm/max-turns-cut? resp)))))

  (testing "given an API error → its result text is the error message"
    (let [frame (assoc answer-frame :is_error true :terminal_reason "api_error"
                       :stop_reason "stop_sequence" :result "API Error: 400 fake bad request")
          {resp :response} (buffered-claude-chat frame 1)]
      (is (not (llm/success? resp)))
      (is (= (:result frame) (get-in resp [:error :message])))
      (is (not (llm/max-turns-cut? resp)))))

  (testing "given the CLI's rate-limit notice → a rate-limit error, as in plain text"
    (let [frame (assoc answer-frame :result "You've hit your limit · resets 7pm (America/Los_Angeles)")
          {resp :response} (buffered-claude-chat frame 0)]
      (is (not (llm/success? resp)))
      (is (= "rate_limit" (get-in resp [:error :type])))
      (is (= (msg/t :cli-output.system/claude-rate-limited {:notice (:result frame)})
             (get-in resp [:error :message]))))))
