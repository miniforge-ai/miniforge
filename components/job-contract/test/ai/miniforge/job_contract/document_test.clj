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
(ns ai.miniforge.job-contract.document-test
  "A body schema's JSON Schema document is spelled as the wire spells it,
   in the ECMA-262 regular expression dialect, with sorted keys."
  (:require
   [ai.miniforge.job-contract.document :as document]
   [ai.miniforge.job-contract.record :as record]
   [ai.miniforge.job-contract.schema :as schema]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} parsed
  [body-schema]
  (json/parse-string (document/document body-schema)))

(deftest ^{:stratum 0} test-names-are-snake-case-and-keys-sorted
  (testing "given a closed map with a kebab-case key and enum → snake_case names, keys in order"
    (is (= (str "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"additionalProperties\":false,"
                "\"properties\":{\"run_id\":{\"enum\":[\"not_found\"],\"type\":\"string\"}},\"required\":[\"run_id\"],"
                "\"type\":\"object\"}")
           (document/document [:map {:closed true} [:run-id [:enum :not-found]]])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-patterns-timestamps-and-numbers-are-portable
  (testing "given a pattern anchored with \\A and \\z → anchored with ^ and $"
    (is (= "^[0-9a-f]{64}$" (get (parsed [:re #"\A[0-9a-f]{64}\z"]) "pattern"))))
  (testing "given a Timestamp → a date-time string"
    (is (= {"type" "string" "format" "date-time"} (dissoc (parsed record/Timestamp) "$schema"))))
  (testing "given a JSON value → a plain number, no infinite bound, no internal name"
    (let [text (document/document schema/Json)]
      (is (not (re-find #"Infinity|ai\.miniforge|::" text)))
      (is (str/includes? text "{\"type\":\"number\"}")))))
