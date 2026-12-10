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
(ns ai.miniforge.llm.stream-parse-anomaly-test
  "A CLI stream line the parser cannot parse is an anomaly the streaming
   call counts and reports, not a line dropped without a trace."
  (:require
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [cheshire.core :as json]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.protocols.impl.llm-client :as impl]
   [ai.miniforge.llm.protocols.impl.llm-client.cli-output :as cli-output]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]
   [ai.miniforge.llm.protocols.records.llm-client :as records]
   [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} turn-usage
  "The usage the Codex turn reports; arbitrary but distinct counts."
  {:input_tokens 100 :output_tokens 20})

(def ^{:stratum 0} not-json-line
  "A line a CLI might write to stdout that no JSON parser accepts."
  "warning: not json {")

(def ^{:stratum 0} preview-chars
  "How many characters of an unparseable line the anomaly keeps."
  (settings/client-default [:stream :parse-anomaly-preview-chars]))

(def ^{:stratum 0} sample-limit
  "How many parse anomalies a streaming response keeps."
  (settings/client-default [:stream :parse-anomaly-samples]))

(defn ^{:stratum 0} streamed-codex-response
  "Run a Codex client whose CLI writes `lines`, then exits 0."
  [lines]
  (let [client (records/create-client
                {:backend :codex
                 :stream-exec-fn (fn [_cmd on-line _opts]
                                   (doseq [line lines]
                                     (on-line line))
                                   {:out "" :err "" :exit 0})})]
    (llm/complete-stream client {:prompt "Answer."} (fn [_] nil))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} codex-events
  "One `codex exec` turn: an answer, then the usage."
  [{:type "thread.started" :thread_id "0199a213-81c0-7800-8aa1-bbab2a035a53"}
   {:type "item.completed"
    :item {:id "item_0" :type "agent_message" :text "Done."}}
   {:type "turn.completed" :usage turn-usage}])

(deftest ^{:stratum 1} unparseable-line-is-an-anomaly-test
  (doseq [[backend parse] [[:claude impl/parse-claude-stream-line]
                           [:codex impl/parse-codex-stream-line]]]
    (testing (str (name backend) ": a line that is not JSON")
      (let [result (parse not-json-line)]
        (is (anomaly/anomaly? result))
        (is (= :fault (:anomaly/type result)))
        (is (= backend (get-in result [:anomaly/data :backend])))
        (is (= not-json-line (get-in result [:anomaly/data :line-preview])))
        (is (= (count not-json-line) (get-in result [:anomaly/data :line-length])))
        (is (str/starts-with? (:anomaly/message result)
                              (str "Unparseable " (name backend) " stream line: ")))))
    (testing (str (name backend) ": a blank line is still nil")
      (is (nil? (parse "")))
      (is (nil? (parse "   "))))
    (testing (str (name backend) ": the preview keeps only the line's first characters")
      (let [line (apply str "{" (repeat (* 2 preview-chars) "x"))
            data (:anomaly/data (parse line))]
        (is (= (count line) (:line-length data)))
        (is (= (subs line 0 preview-chars) (:line-preview data)))))))

(deftest ^{:stratum 1} record-parse-anomaly-counts-all-keeps-the-first-test
  (let [extra 2
        samples (mapv #(cli-output/stream-parse-anomaly :claude (str "bad " %)
                                                        (Exception. "boom"))
                      (range (+ sample-limit extra)))
        report (reduce cli-output/record-parse-anomaly {} samples)]
    (is (= (count samples) (:count report)))
    (is (= (map #(dissoc % :anomaly/at) (take sample-limit samples))
           (:samples report)))
    (testing "the report reads back as EDN, as the log reader needs"
      (is (= report (edn/read-string (pr-str report)))))))

(deftest ^{:stratum 1} stream-with-parser-skips-anomalies-test
  (let [content (atom "")
        chunks (atom [])
        handler (impl/stream-with-parser impl/parse-claude-stream-line
                                         #(swap! chunks conj %)
                                         nil content (atom nil) (atom nil)
                                         (atom []) (atom nil) (atom nil) (atom nil))]
    (handler not-json-line)
    (is (= "" @content))
    (is (empty? @chunks) "an anomaly is no chunk")))

(deftest ^{:stratum 1} parse-anomalies-are-logged-before-the-fallback-test
  (testing "a stream of only unparseable lines falls back to a second call;
            the warning is logged before it, so a failing fallback keeps it"
    (let [[logger entries] (log/collecting-logger)
          client (records/create-client
                  {:backend :codex
                   :logger logger
                   :stream-exec-fn (fn [_cmd on-line _opts]
                                     (on-line not-json-line)
                                     {:out "" :err "" :exit 0})
                   :exec-fn (fn [& _]
                              (throw (IllegalStateException. "fallback call failed")))})]
      (is (thrown? IllegalStateException
                   (llm/complete-stream client {:prompt "Answer."} (fn [_] nil))))
      (let [warnings (filter #(= :agent/stream-parse-anomalies (:log/event %)) @entries)]
        (is (= 1 (count warnings)))
        (is (= 1 (get-in (first warnings) [:data :count])))
        (is (= :codex (get-in (first warnings) [:data :backend])))))))

(deftest ^{:stratum 1} parse-anomalies-are-logged-when-the-stream-throws-test
  (testing "a stream that throws after a bad line still logs it, and the exception propagates"
    (let [[logger entries] (log/collecting-logger)
          client (records/create-client
                  {:backend :codex
                   :logger logger
                   :stream-exec-fn (fn [_cmd on-line _opts]
                                     (on-line not-json-line)
                                     (throw (InterruptedException. "cancelled")))})]
      (is (thrown? InterruptedException
                   (llm/complete-stream client {:prompt "Answer."} (fn [_] nil))))
      (let [warnings (filter #(= :agent/stream-parse-anomalies (:log/event %)) @entries)]
        (is (= 1 (count warnings)))
        (is (= 1 (get-in (first warnings) [:data :count])))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} streaming-response-reports-parse-anomalies-test
  (testing "an unparseable line between valid ones is counted; the rest still parse"
    (let [lines (map json/generate-string codex-events)
          resp (streamed-codex-response (concat (take 2 lines)
                                                ["Error: not a JSON event"]
                                                (drop 2 lines)))
          report (:stream-parse-anomalies resp)]
      (is (:success resp))
      (is (= "Done.\n" (:content resp)))
      (is (= (+ (:input_tokens turn-usage) (:output_tokens turn-usage)) (:tokens resp))
          "the usage line after the bad line still counts")
      (is (= 1 (:count report)))
      (is (= :codex (get-in report [:samples 0 :anomaly/data :backend])))
      (is (= "Error: not a JSON event"
             (get-in report [:samples 0 :anomaly/data :line-preview])))))
  (testing "a stream with no unparseable line carries no report"
    (let [resp (streamed-codex-response (map json/generate-string codex-events))]
      (is (:success resp))
      (is (not (contains? resp :stream-parse-anomalies))))))
