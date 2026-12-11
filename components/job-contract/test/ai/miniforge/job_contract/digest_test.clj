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
(ns ai.miniforge.job-contract.digest-test
  "A request hash depends on the request's value only: JSON spelling does
   not move it, any change of content or array order does, and the hashed
   form is pinned so stored hashes stay comparable."
  (:require
   [ai.miniforge.job-contract.fixtures :as f]
   [ai.miniforge.job-contract.interface :as contract]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.util Locale]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private pinned-submit-hash
  "The hash of `(f/submit-body)` when the hashed form was fixed. If this
   changes, every stored admission hash stops matching its retries."
  "21d4ffd004df2fd8a9e23406aff54e1b04f204e25bcc1ee952f8411edea14359")

(def ^{:stratum 0} ^:private pinned-large-integer-hash
  "The hash of a submit whose input `n` is 10^30, as `number-submit` spells
   it from 1e30. It pins the form an integer beyond a long hashes in."
  "72061be2ddfabcb94653d3664345af34f93b2cf438bd9f3037a17042fff11aa7")

(def ^{:stratum 0} ^:private uuid-pattern
  #"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

(defn- ^{:stratum 0} submit-hash
  [text]
  (contract/request-hash :submit (contract/read-submit text)))

(defn- ^{:stratum 0} number-submit
  "JSON of a submit whose input `n` is the JSON number `literal`, spelled
   as a client sent it."
  [literal]
  (str/replace (f/->json (f/submit-body "inputs" {"n" "@@"})) "\"@@\"" literal))

(defn- ^{:stratum 0} prompt-submit
  "JSON of a submit whose prompt is `escape`, a JSON string escape, spelled
   as a client sent it."
  [escape]
  (str/replace (f/->json (f/submit-body "inputs" {"prompt" "@@"})) "@@" escape))

(deftest ^{:stratum 0} test-kinds-never-share-a-hash
  (testing "given one value hashed as a submit and as a control → two hashes"
    (let [value (contract/read-submit (f/->json (f/submit-body)))]
      (is (not= (contract/request-hash :submit value) (contract/request-hash :control value))))))

(deftest ^{:stratum 0} test-unknown-kind-is-a-programmer-error
  (is (thrown? IllegalArgumentException (contract/request-hash :query {}))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-hash-ignores-json-spelling
  (testing "given one submit with keys reordered and whitespace added → one hash"
    (is (= (submit-hash (f/->json (f/submit-body)))
           (submit-hash (json/generate-string (into (sorted-map) (f/submit-body)) {:pretty true})))))
  (testing "given one control with its uuids in capitals → one hash"
    (let [text     (f/->json (f/control-body "cancel"))
          capitals (str/replace text uuid-pattern #(.toUpperCase ^String % Locale/ROOT))]
      (is (not= text capitals))
      (is (= (contract/request-hash :control (contract/read-control text))
             (contract/request-hash :control (contract/read-control capitals))))))
  (testing "given one number spelled several ways, as an integer, a decimal or with an exponent → one hash"
    (doseq [spellings [["2.5" "2.50" "25e-1" "2.500E0"]
                       ["2" "2.0" "2e0" "20e-1"]
                       ["0" "-0" "0.0" "-0.0" "0e5"]
                       ["1000000000000000000000000000000" "1e30" "1.0E+30"]
                       ["9007199254740993" "9007199254740993.0"]]]
      (is (apply = (map (comp submit-hash number-submit) spellings)) (pr-str spellings)))))

(deftest ^{:stratum 1} test-hash-follows-content
  (testing "given a changed field, a dropped limit, or the same input array in another order → another hash"
    (let [hashes (map (comp submit-hash f/->json)
                      [(f/submit-body "inputs" {"paths" ["src" "test"]})
                       (f/submit-body "inputs" {"paths" ["test" "src"]})
                       (f/submit-body "inputs" {"prompt" "Add a health check."})
                       (f/submit-body "workflow" {"id" "widget-fix" "version" "1.2.1"})
                       (f/submit-body "resources" {"cpu_millicores" 500})
                       (dissoc (f/submit-body) "resources")
                       (f/submit-body)])]
      (is (apply distinct? hashes))))
  (testing "given two numbers one double cannot tell apart, or 2^64 and the 0 a long would wrap it to → two hashes"
    (doseq [pair [["9007199254740992.0" "9007199254740993.0"]
                  ["9007199254740992" "9007199254740993"]
                  ["18446744073709551616" "0"]]]
      (is (apply not= (map (comp submit-hash number-submit) pair)) (pr-str pair)))))

(deftest ^{:stratum 1} test-lone-surrogate-is-refused-before-hashing
  (testing "given prompts that differ only by a lone surrogate versus ? → the first is refused, the second hashes"
    ;; content-hash encodes strings as UTF-8, which turns a lone surrogate
    ;; into ?, so only the refusal on read keeps the two hashes apart.
    (is (= [:invalid-input :anomalies.job-contract/forbidden-code-point]
           ((juxt :anomaly/type :anomaly/subtype) (contract/read-submit (prompt-submit "\\ud800")))))
    (is (re-matches #"[0-9a-f]{64}" (submit-hash (prompt-submit "?"))))))

(deftest ^{:stratum 1} test-hash-ignores-the-callers-printer-settings
  (testing "given *print-length* 0, *print-level* 1 and *print-meta* → the hashes computed without them"
    (let [submit (contract/read-submit (f/->json (f/submit-body)))
          other (contract/read-submit (f/->json (f/submit-body "inputs" {"prompt" "Add a health check."})))
          hashes #(vector (contract/request-hash :submit submit) (contract/request-hash :control submit)
                          (contract/request-hash :submit other))
          plain (hashes)]
      (is (= plain (binding [*print-length* 0 *print-level* 1 *print-meta* true] (hashes))))
      (is (apply distinct? plain))
      (is (= pinned-submit-hash (first plain))))))

(deftest ^{:stratum 1} test-hashed-form-is-pinned
  (testing "given the fixture submit → the pinned hash"
    (is (= pinned-submit-hash (submit-hash (f/->json (f/submit-body))))))
  (testing "given a submit holding 10^30 → the pinned hash"
    (is (= pinned-large-integer-hash (submit-hash (number-submit "1e30"))))))
