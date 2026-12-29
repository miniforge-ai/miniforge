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
(ns ai.miniforge.pr-lifecycle.fix-gate-message-test
  "The text of a failed fix gate's error: a secrets error keeps its commit
   ids and has its file names redacted; any other error is redacted whole."
  (:require
   [ai.miniforge.pr-lifecycle.fix-gate-message :as sut]
   [ai.miniforge.redaction.interface :as redaction]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} card-shaped-id
  "A commit id whose first 12 characters are digits that pass the Luhn
   check, the short id the secrets gate names."
  "123456789015abcdef0123456789abcdef012345")

(def ^{:stratum 0} credential
  "A value with an access key's shape."
  "AKIAIOSFODNN7EXAMPLE")

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-secrets-error-keeps-its-commit-ids-and-redacts-its-file-names
  (testing "given a secrets error at a line committed with a card-shaped short id, and at a file whose name holds a credential → the id as written, the file name redacted"
    (let [text (sut/error-text {:type      :secrets-detected
                                :message   "ignored"
                                :locations [{:file "settings.txt" :line 1 :commit card-shaped-id}
                                            {:file (str "keys/" credential ".txt") :line 2}]})]
      (is (str/includes? (redaction/redact "(123456789015)") (redaction/marker)) "the short id alone is redacted")
      (is (str/includes? text "settings.txt:1 (123456789015)"))
      (is (not (str/includes? text credential)))
      (is (str/includes? text (str "keys/" (redaction/marker) ".txt:2"))))))

(deftest ^{:stratum 1} test-another-gate-error-is-redacted-whole
  (testing "given a syntax error whose message repeats a credential → the message with the credential redacted; given no message → nil"
    (is (= (str "src/a.clj:1: unexpected " (redaction/marker))
           (sut/error-text {:type :syntax-error :message (str "src/a.clj:1: unexpected " credential)})))
    (is (nil? (sut/error-text {:type :syntax-error})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
