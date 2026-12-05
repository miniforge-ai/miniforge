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
(ns ai.miniforge.agent.parser-validation-test
  "Tests for agent response parser validation.
   
   Tests that parsers correctly validate parsed EDN is a map
   and reject other types (Symbol, List, etc.), and read a fenced map
   whose strings quote fenced code."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest testing is]]
            [ai.miniforge.agent.planner :as planner]
            [ai.miniforge.agent.releaser :as releaser]
            [ai.miniforge.agent.reviewer.llm-response :as llm-response]
            [ai.miniforge.agent.implementer.code :as impl-code]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} review-quoting-a-fence
  "A :changes-requested review whose suggestion quotes a fenced code
   sample. The releaser and implementer parsers accept any map, so it
   serves them too."
  {:review/decision :changes-requested
   :review/summary  "one blocking issue"
   :review/issues   [{:severity    :blocking
                      :file        "src/example.clj"
                      :line        12
                      :description "re-find runs twice on the same line"
                      :suggestion  "Bind the match once:\n```clojure\n(when-let [m (re-find p s)] m)\n```"}]})

(def ^{:stratum 0} fenced-map-parsers
  "Agent parsers that read one EDN map from a fenced block or plain text."
  {:releaser    releaser/parse-release-response
   :reviewer    llm-response/parse-review-response
   :implementer impl-code/parse-code-response})

(defn- ^{:stratum 0} llm-edn
  "M printed the way an LLM writes EDN: newlines inside strings are raw, so
   a fence quoted in a string starts its own line."
  [m]
  (str/replace (pr-str m) "\\n" "\n"))

(deftest ^{:stratum 0} parse-plan-response-validation-test
  (testing "parse-plan-response validates result is a map"
    
    (testing "returns nil for Symbol"
      (let [response "Create"]  ; Parses as Symbol
        (is (nil? (planner/parse-plan-response response)))))
    
    (testing "returns nil for List"
      (let [response "(+ 1 2)"]  ; Parses as List
        (is (nil? (planner/parse-plan-response response)))))
    
    (testing "returns nil for Keyword"
      (let [response ":my-keyword"]  ; Parses as Keyword
        (is (nil? (planner/parse-plan-response response)))))
    
    (testing "returns nil for String literal"
      (let [response "\"hello\""]  ; Parses as String
        (is (nil? (planner/parse-plan-response response)))))
    
    (testing "returns nil for Number"
      (let [response "42"]  ; Parses as Number
        (is (nil? (planner/parse-plan-response response)))))
    
    (testing "returns map when valid EDN map"
      (let [response "{:plan/id #uuid \"123e4567-e89b-12d3-a456-426614174000\" :plan/name \"test\"}"]
        (is (map? (planner/parse-plan-response response)))
        (is (= "test" (:plan/name (planner/parse-plan-response response))))))
    
    (testing "returns map from code block"
      (let [response "```clojure\n{:plan/id #uuid \"123e4567-e89b-12d3-a456-426614174000\" :plan/name \"test\"}\n```"]
        (is (map? (planner/parse-plan-response response)))
        (is (= "test" (:plan/name (planner/parse-plan-response response))))))
    
    (testing "returns nil for unparseable content"
      (let [response "{:invalid edn"]  ; Missing closing brace and value for :invalid
        (is (nil? (planner/parse-plan-response response)))))))

(deftest ^{:stratum 0} parse-code-response-validation-test
  (testing "parse-code-response validates result is a map"
    
    (testing "returns nil for Symbol"
      (let [response "Implement"]  ; Parses as Symbol
        (is (nil? (impl-code/parse-code-response response)))))
    
    (testing "returns nil for List"
      (let [response "(defn foo [])"]  ; Parses as List
        (is (nil? (impl-code/parse-code-response response)))))
    
    (testing "returns map when valid EDN map"
      (let [response "{:code/id #uuid \"123e4567-e89b-12d3-a456-426614174000\" :code/files []}"]
        (is (map? (impl-code/parse-code-response response)))
        (is (vector? (:code/files (impl-code/parse-code-response response))))))
    
    (testing "returns map from code block"
      (let [response "```edn\n{:code/id #uuid \"123e4567-e89b-12d3-a456-426614174000\" :code/files []}\n```"]
        (is (map? (impl-code/parse-code-response response)))))

    (testing "extracts inline {:status :already-implemented} from reasoning text"
      (let [response "Looking at the existing files, this feature is already fully implemented.\n\n{:status :already-implemented :summary \"The login module already exists with email verification.\"}"]
        (is (= :already-implemented (:status (impl-code/parse-code-response response))))
        (is (string? (:summary (impl-code/parse-code-response response))))))

    (testing "returns nil for reasoning text without EDN map"
      (let [response "I've analyzed the codebase and the feature looks good. No changes needed."]
        (is (nil? (impl-code/parse-code-response response)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} fenced-review
  "`review-quoting-a-fence` in a ```clojure block, as the reviewer returns it."
  (str "```clojure\n" (llm-edn review-quoting-a-fence) "\n```"))

(def ^{:stratum 1} unclosed-fenced-review
  "`fenced-review` cut off before its closing fence."
  (str "```clojure\n" (llm-edn review-quoting-a-fence)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-parsers-read-a-map-that-quotes-a-fence
  (testing "given a fenced map whose string quotes a fenced code sample → each parser reads the whole map"
    (doseq [[role parse] fenced-map-parsers]
      (is (= review-quoting-a-fence (parse fenced-review)) (str role))))
  (testing "given a fenced map with no closing fence → each parser reads the map"
    (doseq [[role parse] fenced-map-parsers]
      (is (= review-quoting-a-fence (parse unclosed-fenced-review)) (str role)))))
