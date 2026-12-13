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
   and reject other types (Symbol, List, etc.), and read a bare or fenced
   map whose strings quote fenced code."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest testing is]]
            [ai.miniforge.agent.planner.plan :as planner-plan]
            [ai.miniforge.agent.releaser :as releaser]
            [ai.miniforge.agent.reviewer.llm-response :as llm-response]
            [ai.miniforge.agent.implementer.code :as impl-code]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} review-suggesting
  "A :changes-requested review with one blocking issue whose suggestion is
   SUGGESTION. The releaser and implementer parsers accept any map, so it
   serves them too."
  [suggestion]
  {:review/decision :changes-requested
   :review/summary  "one blocking issue"
   :review/issues   [{:severity    :blocking
                      :file        "src/example.clj"
                      :line        12
                      :description "re-find runs twice on the same line"
                      :suggestion  suggestion}]})

(def ^{:stratum 0} quoted-map-suggestion
  "A suggestion quoting a fenced EDN map that each parser would accept on
   its own."
  "Return a map:\n```edn\n{:status :ok}\n```")

(def ^{:stratum 0} edn-map-parsers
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
        (is (nil? (planner-plan/parse-plan-response response)))))
    
    (testing "returns nil for List"
      (let [response "(+ 1 2)"]  ; Parses as List
        (is (nil? (planner-plan/parse-plan-response response)))))
    
    (testing "returns nil for Keyword"
      (let [response ":my-keyword"]  ; Parses as Keyword
        (is (nil? (planner-plan/parse-plan-response response)))))
    
    (testing "returns nil for String literal"
      (let [response "\"hello\""]  ; Parses as String
        (is (nil? (planner-plan/parse-plan-response response)))))
    
    (testing "returns nil for Number"
      (let [response "42"]  ; Parses as Number
        (is (nil? (planner-plan/parse-plan-response response)))))
    
    (testing "returns map when valid EDN map"
      (let [response "{:plan/id #uuid \"123e4567-e89b-12d3-a456-426614174000\" :plan/name \"test\"}"]
        (is (map? (planner-plan/parse-plan-response response)))
        (is (= "test" (:plan/name (planner-plan/parse-plan-response response))))))
    
    (testing "returns map from code block"
      (let [response "```clojure\n{:plan/id #uuid \"123e4567-e89b-12d3-a456-426614174000\" :plan/name \"test\"}\n```"]
        (is (map? (planner-plan/parse-plan-response response)))
        (is (= "test" (:plan/name (planner-plan/parse-plan-response response))))))
    
    (testing "returns nil for unparseable content"
      (let [response "{:invalid edn"]  ; Missing closing brace and value for :invalid
        (is (nil? (planner-plan/parse-plan-response response)))))))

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

(def ^{:stratum 1} reviews-quoting-fences
  "Reviews whose suggestion quotes a fenced sample: a ```clojure form, a
   shell sample whose fence line ends before the string closes, and an EDN
   map each parser would accept on its own."
  (mapv review-suggesting
        ["Bind the match once:\n```clojure\n(when-let [m (re-find p s)] m)\n```"
         "Run the suite:\n```bash\nbb test\n```\n"
         quoted-map-suggestion]))

(def ^{:stratum 1} malformed-review-quoting-a-map
  "A review whose one issue has line 0, which the reviewer's issue check
   rejects, and whose suggestion quotes a fenced EDN map."
  (assoc-in (review-suggesting quoted-map-suggestion) [:review/issues 0 :line] 0))

(defn- ^{:stratum 1} fenced
  "REVIEW in a ```clojure block, as the reviewer returns it."
  [review]
  (str "```clojure\n" (llm-edn review) "\n```"))

(defn- ^{:stratum 1} unclosed-fenced
  "REVIEW in a ```clojure block cut off before its closing fence."
  [review]
  (str "```clojure\n" (llm-edn review)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-parsers-read-a-map-that-quotes-a-fence
  (testing "given a bare map whose string quotes a fenced code sample → each parser reads the whole map"
    (doseq [[role parse] edn-map-parsers
            review reviews-quoting-fences]
      (is (= review (parse (llm-edn review))) (str role))))
  (testing "given a fenced map whose string quotes a fenced code sample → each parser reads the whole map"
    (doseq [[role parse] edn-map-parsers
            review reviews-quoting-fences]
      (is (= review (parse (fenced review))) (str role))))
  (testing "given a fenced map with no closing fence → each parser reads the map"
    (doseq [[role parse] edn-map-parsers
            review reviews-quoting-fences]
      (is (= review (parse (unclosed-fenced review))) (str role)))))

(deftest ^{:stratum 2} test-reviewer-rejects-a-bare-review-without-reading-its-strings
  (testing "given a bare review the issue check rejects → the reviewer returns nil, not the map its suggestion quotes"
    (is (nil? (llm-response/parse-review-response (llm-edn malformed-review-quoting-a-map))))))
