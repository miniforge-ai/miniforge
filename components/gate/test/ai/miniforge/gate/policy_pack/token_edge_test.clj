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
(ns ai.miniforge.gate.policy-pack.token-edge-test
  (:require
   [ai.miniforge.gate.policy-pack.token-edge :as token-edge]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} whole-occurrences-test
  (testing "an end EDGES names does not run on into a longer token"
    (is (= [6] (token-edge/whole-occurrences "(try+ (try (f))" "(try" #{:start :end})))
    (is (= [4] (token-edge/whole-occurrences "x-y y" "y" #{:start :end})))
    (is (= [4] (token-edge/whole-occurrences "the default." "default" #{:start :end}))
        "a full stop ends a word")
    (is (= [0] (token-edge/whole-occurrences "Note: the value" "Note" #{:start :end}))
        "so does a colon before a space"))
  (testing "a `.` inside a name is part of it, and so is the second colon of `::`"
    (is (= [12] (token-edge/whole-occurrences "(try.foo x) (try y)" "(try" #{:start :end})))
    (is (= [25] (token-edge/whole-occurrences "(clojure.string/join x) (string/join y)" "string/join" #{:start :end})))
    (is (= [9] (token-edge/whole-occurrences "{::u/k 1 :u/k 2}" ":u/k" #{:start :end}))))
  (testing "the reader's quote and var-quote are not part of the symbol after them"
    (is (= [4] (token-edge/whole-occurrences "(f 'foo)" "foo)" #{:start :end})))
    (is (= [5] (token-edge/whole-occurrences "(f #'foo)" "foo)" #{:start :end})))
    (is (empty? (token-edge/whole-occurrences "(f x'foo)" "foo)" #{:start :end}))
        "a quote inside a symbol is the symbol's"))
  (testing "a number ends at a reader quote, as the reader ends it"
    (is (= [6] (token-edge/whole-occurrences "(f [1'foo])" "foo]" #{:start :end})))
    (is (= [7] (token-edge/whole-occurrences "(f [+1'foo])" "foo]" #{:start :end}))))
  (testing "a run of dots is a token, and so is a name after one dot"
    (is (= [9] (token-edge/whole-occurrences "(.. x y) (. x y)" "(." #{:start :end})))
    (is (= [14] (token-edge/whole-occurrences "(.getName f) (getName g)" "getName" #{:start :end}))))
  (testing "a long run of token characters is read without overflowing the stack"
    (let [long-run (apply str (repeat 100000 \x))
          text     (str "\"" long-run "\"")]
      (is (= [0] (token-edge/whole-occurrences text (str "\"" long-run) #{:start :end})))
      (is (empty? (token-edge/whole-occurrences text "\"x" #{:start :end})))))
  (testing "a combining mark is part of the name it marks"
    (is (empty? (token-edge/whole-occurrences "(defn xe\u0301foo [] 1)" "foo" #{:start :end})))
    (is (= [1] (token-edge/whole-occurrences "(xe\u0301 1)" "xe\u0301" #{:start :end}))))
  (testing "each place inside a long name is inside it"
    (is (empty? (token-edge/whole-occurrences (str "(f " (apply str (repeat 10000 \x)) ")") "xx" #{:start :end})))
    (is (empty? (token-edge/whole-occurrences (str "(f " (apply str (repeat 10000 "a.")) "a)") "a" #{:start :end}))
        "a dotted one too"))
  (testing "an end EDGES leaves out may stop anywhere"
    (is (= [0 6] (token-edge/whole-occurrences "(try+ (try (f))" "(try" #{:start})))
    (is (= [2 4] (token-edge/whole-occurrences "x-y y" "y" #{:end}))))
  (testing "from an offset"
    (is (= [3 6] (token-edge/whole-occurrences "ab ab ab" "ab" #{} 1))))
  (testing "an empty part, at each index of the text"
    (is (= [0 1 2] (token-edge/whole-occurrences "ab" "" #{:start :end})))))
