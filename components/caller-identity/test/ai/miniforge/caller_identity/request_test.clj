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
(ns ai.miniforge.caller-identity.request-test
  "A signed request's canonical form names every field it covers on its own line, and
   its signature is HMAC-SHA256 of that form under the caller's key."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.conformance-scenario :as s]
   [ai.miniforge.caller-identity.reference.request :as request]
   [ai.miniforge.caller-identity.signed-fixtures :as f]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.charset StandardCharsets]
   [java.util HexFormat]
   [javax.crypto Mac]
   [javax.crypto.spec SecretKeySpec]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private alice (s/id "alice"))

(def ^{:stratum 0} ^:private app-a-key (get f/signing-keys "app-a"))

(defn- ^{:stratum 0} hmac-hex
  "HMAC-SHA256 of `text` under the hex key `key-hex`, computed here apart from the code
   under test."
  [key-hex ^String text]
  (let [mac (Mac/getInstance "HmacSHA256")]
    (.init mac (SecretKeySpec. (.parseHex (HexFormat/of) key-hex) "HmacSHA256"))
    (.formatHex (HexFormat/of) (.doFinal mac (.getBytes text StandardCharsets/UTF_8)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} header-lines
  "The Idempotency-Key and Content-Type lines of the canonical form of `received`."
  [received]
  (subvec (str/split (request/canonical (f/unsigned "app-a" alice :request received)) #"\n" -1) 6 8))

(deftest ^{:stratum 1} test-signature-is-hmac-of-the-canonical-form
  (let [material (f/unsigned "app-a" alice)
        signature (request/signature app-a-key material)]
    (testing "given a key and a request → HMAC-SHA256 of the canonical form, lowercase hex"
      (is (= (hmac-hex app-a-key (request/canonical material)) signature))
      (is (re-matches #"[0-9a-f]{64}" signature)))
    (testing "given the signature sent → signed; any other text, or none → not signed"
      (is (request/signed? app-a-key (assoc material :material/signature signature)))
      (doseq [other [(str/upper-case signature) (str (subs signature 1) "0")
                     (request/signature (get f/signing-keys "app-b") material) "" nil]]
        (is (not (request/signed? app-a-key (assoc material :material/signature other))) (pr-str other))))
    (testing "given a key that is not exactly 32 bytes of lowercase hex → invalid-input, naming no key"
      (doseq [bad [(subs app-a-key 1) (str/upper-case app-a-key) (subs app-a-key 0 62) (str app-a-key "00") nil]]
        (let [refusal (request/signature bad material)]
          (is (= :anomalies.caller-identity/invalid-input (anomaly/subtype refusal)) (pr-str bad))
          (is (not (str/includes? (str/lower-case (pr-str refusal)) (subs app-a-key 2 40))) (pr-str bad)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-canonical-form-covers-every-field
  (testing "given a submit → one line per field: scheme, method, target, time, caller, principal, headers, body hash"
    (is (= (str/join "\n" ["miniforge-request-v1" "POST" "/v1/jobs?trace=1" (f/at-offset 0) "app-a" (str alice)
                           "=key-1" "=application/json" (f/sha256-hex "{}")])
           (request/canonical (f/unsigned "app-a" alice)))))
  (testing "given each header absent, empty or set → a different line"
    (is (= ["-" "-"] (header-lines (dissoc (f/received) :request/idempotency-key :request/content-type))))
    (is (= ["=" "="] (header-lines (f/received :request/idempotency-key "" :request/content-type ""))))
    (is (= ["=-" "=text/plain"]
           (header-lines (f/received :request/idempotency-key "-" :request/content-type "text/plain"))))))
