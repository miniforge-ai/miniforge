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
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.util Base64)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fake-value
  "A visibly fake credential in the Anthropic key alphabet."
  (str "sk-ant-api03-FAKE-TEST-VALUE-" (str/join (repeat 7 "notarealkey0"))))

(def ^{:stratum 0} fake-token "FAKEtokenFAKEtokenFAKEtokenFAKEtokenFAKEtok")

(defn- ^{:stratum 0} fake-value-of
  "A visibly fake credential of `n` bytes."
  [n]
  (subs (str "sk-ant-api03-FAKE-TEST-VALUE-" (str/join (repeat 12 "notarealkey0"))) 0 n))

(def ^{:stratum 0} codecs
  "Each base64 encoding §5.8.8 matches, with its decoder and the
   characters of its alphabet as a regex class body."
  [[(Base64/getEncoder) (Base64/getDecoder) "A-Za-z0-9+/"]
   [(.withoutPadding (Base64/getEncoder)) (Base64/getDecoder) "A-Za-z0-9+/"]
   [(Base64/getUrlEncoder) (Base64/getUrlDecoder) "A-Za-z0-9_-"]
   [(.withoutPadding (Base64/getUrlEncoder)) (Base64/getUrlDecoder) "A-Za-z0-9_-"]])

(defn- ^{:stratum 0} decoded
  "`s` decoded by `decoder` to latin-1, or nil when it is not base64 in
   `alphabet`: whole groups, then at most one partial group."
  [^java.util.Base64$Decoder decoder alphabet ^String s]
  (when (re-matches (re-pattern (format "(?:[%1$s]{4})*(?:[%1$s]{2}==|[%1$s]{3}=|[%1$s]{2,3})?" alphabet)) s)
    (String. (.decode decoder s) "ISO-8859-1")))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} r (redact/redactor fake-value fake-token))

(deftest ^{:stratum 1} test-a-blank-or-short-value-gets-no-redactor
  (doseq [v [nil "" "   " "sk-short" (subs fake-value 0 (dec redact/min-value-bytes))]]
    (is (= {:refusal :value-too-short} (redact/redactor v fake-token)) (pr-str v)))
  (is (:pattern (redact/redactor (subs fake-value 0 redact/min-value-bytes) fake-token))))

(deftest ^{:stratum 1} test-a-base64-echo-inside-a-longer-string-still-decodes
  (testing (str "given a value of each length mod 3, 0 to 2 bytes before it, a byte after it whose high bits are"
                " zero or not, and each base64 encoding → the redacted echo decodes, keeps the text after the"
                " value, and no longer holds the value")
    (doseq [n       [108 111 112 113]
            :let    [value    (fake-value-of n)
                     redactor (redact/redactor value fake-token)]
            before  ["" "a" "ab"]
            after   ["" "\n" " " "\"" "t"]
            [encoder decoder alphabet] codecs
            :let    [tail  (when (seq after) (str after "rest"))
                     echo  (.encodeToString ^java.util.Base64$Encoder encoder
                                            (.getBytes (str before value tail) "ISO-8859-1"))
                     out   (decoded decoder alphabet (redact/redact redactor echo))
                     where (pr-str {:n n :before before :after after :alphabet alphabet :echo echo})]]
      (is (some? out) where)
      (is (str/ends-with? (str out) (str tail)) where)
      (is (not (str/includes? (str out) (subs value 2 (- n 2)))) where))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-bodies-are-matched-exactly-and-names-without-case
  (let [lower (str/lower-case fake-value)]
    (is (= (str "a " fake-token " b") (redact/redact r (str "a " fake-value " b"))))
    (is (= (str "a " lower " b") (redact/redact r (str "a " lower " b"))) "the body pattern is exact")
    (is (not (str/includes? (redact/redact-name r (str "x-" lower)) lower)))
    (is (not (str/includes? (redact/redact-name r (str "x-" (str/upper-case fake-value))) (str/upper-case fake-value))))))

(deftest ^{:stratum 2} test-every-form-is-replaced-by-the-token-form
  (doseq [:let  [value-bytes (.getBytes fake-value "UTF-8")
                 token-bytes (.getBytes fake-token "UTF-8")]
          [v t] (map vector
                     (redact/forms value-bytes)
                     (redact/forms token-bytes (redact/base64-source token-bytes (alength value-bytes))))
          :when v]
    (let [out (redact/redact r (str "before " v " after"))]
      (is (not (str/includes? out v)))
      (is (str/includes? out t)))))

(deftest ^{:stratum 2} test-hex-echo-in-either-case-is-replaced
  (let [h (str/join (map #(format "%02x" (int %)) fake-value))]
    (doseq [form [h (str/upper-case h)]]
      (is (not (str/includes? (redact/redact r form) form))))))
