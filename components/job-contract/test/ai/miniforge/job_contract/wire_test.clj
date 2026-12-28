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
(ns ai.miniforge.job-contract.wire-test
  "A body is exactly one JSON value with no repeated key. Request values
   project back to the snake_case JSON they were read from, and a value
   holding a field the contract does not declare is never written."
  (:require
   [ai.miniforge.job-contract.fixtures :as f]
   [ai.miniforge.job-contract.interface :as contract]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private control-kinds ["cancel" "input" "approval_decision" "acceptance_decision"])

(defn- ^{:stratum 0} with-policy-revision
  "An approval decision bound to `revision`, the Authorizer's own label."
  [revision]
  (assoc-in (f/control-body "approval_decision") ["expected" "policy_revision"] revision))

(def ^{:stratum 0} ^:private noncharacters
  "Noncharacters as a JSON escape and as the string that escape reads as:
   both ends of U+FDD0 to U+FDEF, the BMP's last two, U+1FFFE and U+10FFFF."
  [["\\ufdd0" "\ufdd0"] ["\\ufdef" "\ufdef"] ["\\ufffe" "\ufffe"] ["\\uffff" "\uffff"]
   ["\\ud83f\\udffe" "\ud83f\udffe"] ["\\udbff\\udfff" "\udbff\udfff"]])

(defn- ^{:stratum 0} escaped
  "JSON of a submit carrying `inputs`, with each `@@` in it replaced by the
   JSON escape `escape`, so the text holds exactly what a client sent."
  [inputs escape]
  (str/replace (f/->json (f/submit-body "inputs" inputs)) "@@" escape))

(defn- ^{:stratum 0} decimal-trip
  "The input `n` of a submit carrying the JSON number `literal`: as read,
   then as read again after writing it back."
  [literal]
  (let [first-read  (contract/read-submit (str/replace (f/->json (f/submit-body "inputs" {"n" "@@"})) "\"@@\"" literal))
        second-read (contract/read-submit (contract/write-value contract/SubmitRequest first-read))]
    [(get-in first-read [:inputs "n"]) (get-in second-read [:inputs "n"])]))

(defn- ^{:stratum 0} rewritten
  "`text` read with `read-fn`, written back as `schema`, then parsed as plain JSON."
  [read-fn schema text]
  (json/parse-string (contract/write-value schema (read-fn text))))

(deftest ^{:stratum 0} test-body-must-be-one-json-object
  (testing "given no value, a malformed one, a repeated key, a second value, a non-object or infinity → invalid"
    (let [valid (f/->json (f/submit-body))]
      (doseq [text [nil "" "{" "[]" "null"
                    (str "{\"inputs\":{}," (subs valid 1))
                    (str valid " {}")
                    (str/replace valid "2.5" "1e999")]]
        (is (= :invalid-input (:anomaly/type (contract/read-submit text))) (pr-str text))))))

(deftest ^{:stratum 0} test-raw-control-characters-are-refused
  (testing "given a raw newline or tab inside a string, written by hand → invalid; escaped, the same body reads"
    (doseq [[raw escape] [["\n" "\\n"] ["\t" "\\t"]]
            :let [text (str "{\"api_version\":\"1.0\",\"workflow\":{\"id\":\"widget-fix\",\"version\":\"1.2.0\"},"
                            "\"inputs\":{\"prompt\":\"line one" raw "line two\"}}")]]
      (is (= :invalid-input (:anomaly/type (contract/read-submit text))) (pr-str text))
      (is (= (str "line one" raw "line two")
             (get-in (contract/read-submit (str/replace text raw escape)) [:inputs "prompt"]))
          (pr-str text)))))

(deftest ^{:stratum 0} test-undeclared-content-is-never-written
  (testing "given an undeclared field or enum value → a fault, no text"
    (let [submit  (contract/read-submit (f/->json (f/submit-body)))
          control (contract/read-control (f/->json (f/control-body "cancel")))]
      (doseq [[schema value] [[contract/SubmitRequest (assoc submit :tenant-id "tenant-b")]
                              [contract/SubmitRequest (assoc-in submit [:workflow :role] "admin")]
                              [contract/ControlRequest (assoc control :kind :approve-all)]]]
        (is (= :fault (:anomaly/type (contract/write-value schema value))) (pr-str value))))))

(deftest ^{:stratum 0} test-ratios-are-never-written
  (testing "given an input holding a ratio, which Cheshire would write as a rounded double → a fault, no text"
    (let [submit (contract/read-submit (f/->json (f/submit-body)))]
      (is (= [:fault :anomalies.job-contract/invalid-record]
             ((juxt :anomaly/type :anomaly/subtype)
              (contract/write-value contract/SubmitRequest (assoc-in submit [:inputs "n"] 9007199254740993/2)))))
      (testing "and the same value as a decimal → written with every digit"
        (is (str/includes? (contract/write-value contract/SubmitRequest (assoc-in submit [:inputs "n"] 4503599627370496.5M))
                           "4503599627370496.5"))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-requests-write-back-as-read
  (testing "given a submit or a control of each kind → the same JSON value written back"
    (is (= (f/submit-body) (rewritten contract/read-submit contract/SubmitRequest (f/->json (f/submit-body)))))
    (doseq [kind control-kinds
            :let [body (f/control-body kind)]]
      (is (= body (rewritten contract/read-control contract/ControlRequest (f/->json body))) kind))))

(deftest ^{:stratum 1} test-policy-revision-is-opaque
  (testing "given a revision the Authorizer chose, up to 256 visible characters → read and written back as sent"
    (doseq [revision ["bundle-42" (apply str (repeat 256 "a"))]
            :let [body (with-policy-revision revision)]]
      (is (= revision (get-in (contract/read-control (f/->json body)) [:expected :policy-revision])))
      (is (= body (rewritten contract/read-control contract/ControlRequest (f/->json body))) revision)))
  (testing "given a revision with a space, or of 257 characters → refused on reading and on writing"
    (let [control (contract/read-control (f/->json (with-policy-revision "bundle-42")))]
      (doseq [revision ["bundle 42" (apply str (repeat 257 "a"))]]
        (is (= :invalid-input (:anomaly/type (contract/read-control (f/->json (with-policy-revision revision)))))
            revision)
        (is (= :fault (:anomaly/type (contract/write-value contract/ControlRequest
                                                           (assoc-in control [:expected :policy-revision] revision))))
            revision)))))

(deftest ^{:stratum 1} test-forbidden-code-points-are-refused
  (testing "given an unpaired surrogate in a value, a key, deep inside, trailing a string or in a reason → invalid"
    (doseq [text [(escaped {"prompt" "@@"} "\\ud800")
                  (escaped {"@@" 1} "\\ud800")
                  (escaped {"a" {"b" [{"c" ["@@"]}]}} "\\ud800")
                  (escaped {"prompt" "Add a health check@@"} "\\ud800")
                  (escaped {"prompt" "@@ first"} "\\udc00")]]
      (is (= :anomalies.job-contract/forbidden-code-point (:anomaly/subtype (contract/read-submit text))) text))
    (let [text (str/replace (f/->json (f/control-body "cancel" "payload" {"reason" "@@"})) "@@" "\\ud800")]
      (is (= :anomalies.job-contract/forbidden-code-point (:anomaly/subtype (contract/read-control text))))))
  (testing "given a value whose string or key holds an unpaired surrogate → a fault on writing"
    (let [submit (contract/read-submit (f/->json (f/submit-body)))]
      (doseq [value [(assoc-in submit [:inputs "prompt"] "\ud800") (assoc-in submit [:inputs "\ud800"] 1)]]
        (is (= [:fault :anomalies.job-contract/forbidden-code-point]
               ((juxt :anomaly/type :anomaly/subtype) (contract/write-value contract/SubmitRequest value)))
            (pr-str value)))))
  (testing "given a noncharacter as a value or a key → invalid on reading, a fault on writing"
    (let [submit (contract/read-submit (f/->json (f/submit-body)))]
      (doseq [[escape character] noncharacters]
        (doseq [text [(escaped {"prompt" "@@"} escape) (escaped {"@@" 1} escape)]]
          (is (= :anomalies.job-contract/forbidden-code-point (:anomaly/subtype (contract/read-submit text))) text))
        (doseq [value [(assoc-in submit [:inputs "prompt"] character) (assoc-in submit [:inputs character] 1)]]
          (is (= [:fault :anomalies.job-contract/forbidden-code-point]
                 ((juxt :anomaly/type :anomaly/subtype) (contract/write-value contract/SubmitRequest value)))
              escape)))))
  (testing "given the code point beside each end of a noncharacter range → read and written back as sent"
    (doseq [character ["\ufdcf" "\ufdf0" "\ufffd" "\udbff\udffd"]
            :let [submit (contract/read-submit (f/->json (f/submit-body "inputs" {"prompt" character})))]]
      (is (= character (get-in submit [:inputs "prompt"])) (pr-str character))
      (is (= submit (contract/read-submit (contract/write-value contract/SubmitRequest submit))) (pr-str character))))
  (testing "given an emoji, raw or as an escaped surrogate pair → read and written back as sent"
    (doseq [text [(f/->json (f/submit-body "inputs" {"prompt" "Ship it \ud83d\ude80"}))
                  (escaped {"prompt" "Ship it @@"} "\\ud83d\\ude80")]
            :let [submit (contract/read-submit text)]]
      (is (= "Ship it \ud83d\ude80" (get-in submit [:inputs "prompt"])) text)
      (is (= submit (contract/read-submit (contract/write-value contract/SubmitRequest submit))) text))))

(deftest ^{:stratum 1} test-decimals-keep-every-digit
  (testing "given 2^53 and the next decimal up → distinct through reading, writing and reading again"
    (let [low  (decimal-trip "9007199254740992.0")
          high (decimal-trip "9007199254740993.0")]
      (is (= [9007199254740992.0M 9007199254740992.0M] low))
      (is (= [9007199254740993.0M 9007199254740993.0M] high))
      (is (not= (first low) (first high))))))
