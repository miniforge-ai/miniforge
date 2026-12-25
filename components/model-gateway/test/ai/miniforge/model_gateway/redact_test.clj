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
(ns ai.miniforge.model-gateway.redact-test
  (:require
   [ai.miniforge.model-gateway.redact :as redact]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import
   (java.util Base64)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fake-value
  "A visibly fake credential in the Anthropic key alphabet."
  (str "sk-ant-api03-FAKE-TEST-VALUE-" (str/join (repeat 7 "notarealkey0"))))

(def ^{:stratum 0} fake-token "FAKEtokenFAKEtokenFAKEtokenFAKEtokenFAKEtok")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} r (redact/redactor fake-value fake-token))

(deftest ^{:stratum 1} test-a-blank-or-short-value-gets-no-redactor
  (doseq [v [nil "" "   " "sk-short" (subs fake-value 0 (dec redact/min-value-bytes))]]
    (is (= {:refusal :value-too-short} (redact/redactor v fake-token)) (pr-str v)))
  (is (:pattern (redact/redactor (subs fake-value 0 redact/min-value-bytes) fake-token))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-bodies-are-matched-exactly-and-names-without-case
  (let [lower (str/lower-case fake-value)]
    (is (= (str "a " fake-token " b") (redact/redact r (str "a " fake-value " b"))))
    (is (= (str "a " lower " b") (redact/redact r (str "a " lower " b"))) "the body pattern is exact")
    (is (not (str/includes? (redact/redact-name r (str "x-" lower)) lower)))
    (is (not (str/includes? (redact/redact-name r (str "x-" (str/upper-case fake-value))) (str/upper-case fake-value))))))

(deftest ^{:stratum 2} test-every-form-is-replaced-by-the-token-form
  (doseq [[v t] (map vector
                     (redact/forms (.getBytes fake-value "UTF-8"))
                     (redact/forms (.getBytes fake-token "UTF-8")))
          :when v]
    (let [out (redact/redact r (str "before " v " after"))]
      (is (not (str/includes? out v)))
      (is (str/includes? out t)))))

(deftest ^{:stratum 2} test-base64-echo-at-each-offset-loses-the-value
  (let [middle (subs fake-value 3 (- (count fake-value) 3))]
    (doseq [[encoder decoder] [[(Base64/getEncoder) (Base64/getDecoder)]
                               [(Base64/getUrlEncoder) (Base64/getUrlDecoder)]
                               [(.withoutPadding (Base64/getEncoder)) (Base64/getDecoder)]]
            prefix  ["" "a" "ab" "abc"]
            :let    [text    (str prefix fake-value "tail")
                     encoded (.encodeToString encoder (.getBytes text "UTF-8"))
                     out     (redact/redact r (str "{\"echo\":\"" encoded "\"}"))
                     echoed  (second (re-find #"\"echo\":\"([^\"]*)\"" out))
                     decoded (String. (.decode decoder ^String echoed) "ISO-8859-1")]]
      (is (not (str/includes? out encoded)) (str "prefix " (count prefix)))
      (is (not (str/includes? decoded middle)) (str "prefix " (count prefix))))))

(deftest ^{:stratum 2} test-hex-echo-in-either-case-is-replaced
  (let [h (str/join (map #(format "%02x" (int %)) fake-value))]
    (doseq [form [h (str/upper-case h)]]
      (is (not (str/includes? (redact/redact r form) form))))))
