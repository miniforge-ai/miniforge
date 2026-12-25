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
(ns ai.miniforge.model-gateway.response-test
  (:require
   [ai.miniforge.model-gateway.redact :as redact]
   [ai.miniforge.model-gateway.response :as response]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.util Base64)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} value "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0")

(def ^{:stratum 0} token "FAKEtokenFAKEtokenFAKEtokenFAKEtokenFAKEtok")

(deftest ^{:stratum 0} test-plan-streams-only-uncoded-event-streams
  (let [sse {"content-type" ["text/event-stream; charset=utf-8"]}]
    (is (= {:mode :stream} (response/plan 200 sse)))
    (is (= {:mode :buffer :decoding :gzip}
           (response/plan 200 (assoc sse "Content-Encoding" ["gzip"]))))
    (is (= {:mode :buffer :decoding :identity}
           (response/plan 400 {"content-type" ["application/json"]})))
    (is (= {:mode :stream} (response/plan 200 {"Content-Type" ["Text/Event-Stream ;charset=utf-8"]})))
    (is (= {:mode :buffer :decoding :identity}
           (response/plan 200 {"content-type" ["text/event-stream+json"]}))
        "a media type that only starts with text/event-stream is buffered")
    (testing "given a repeated Content-Type or a list in one field → buffered, never streamed"
      (doseq [cts [["text/event-stream; charset=utf-8" "application/json"] ["text/event-stream;charset=utf-8, application/json"]]]
        (is (= {:mode :buffer :decoding :identity} (response/plan 200 {"content-type" cts})) (pr-str cts))))))

(deftest ^{:stratum 0} test-plan-refuses-what-redaction-cannot-read
  (is (= {:refusal :response-partial} (response/plan 206 {})))
  (is (= {:refusal :upgrade-refused} (response/plan 101 {})))
  (doseq [coding ["br" "gzip, br" "compress"]]
    (is (= {:refusal :response-undecodable}
           (response/plan 200 {"content-encoding" [coding]}))
        coding))
  (testing "a repeated Content-Encoding is a list of codings"
    (doseq [codings [["gzip" "gzip"] ["identity" "gzip"] ["gzip" "br"]]]
      (is (= {:refusal :response-undecodable} (response/plan 200 {"content-encoding" codings}))
          (pr-str codings)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-relayed-headers-drop-framing-and-redact-the-rest
  (is (= {"request-id"                       ["req_FAKE"]
          (str "x-echo-" (.toLowerCase token)) [(str "key=" token)]}
         (response/relayed-headers
          (redact/redactor value token)
          {"Request-Id"            ["req_FAKE"]
           "Content-Length"        ["12"]
           "Content-Encoding"      ["identity"]
           "Set-Cookie"            ["__fake=1"]
           "Content-Digest"        ["sha-256=:FAKE=:"]
           "Transfer-Encoding"     ["chunked"]
           "Connection"            ["x-hop" "x-later"]
           "X-Later"               ["2"]
           "X-Hop"                 ["1"]
           (str "X-Echo-" value)   [(str "key=" value)]}))))

(deftest ^{:stratum 1} test-proxy-authentication-fields-are-not-relayed
  (testing "given Proxy-Authenticate and Proxy-Authentication-Info from the upstream → neither is relayed"
    (is (= {"request-id" ["req_FAKE"]}
           (response/relayed-headers
            (redact/redactor value token)
            {"Request-Id"                ["req_FAKE"]
             "Proxy-Authenticate"        ["Basic realm=\"FAKE\""]
             "Proxy-Authentication-Info" ["nextnonce=\"FAKE\""]})))))

(deftest ^{:stratum 1} test-a-header-whose-redacted-name-is-not-a-field-name-is-dropped
  (testing (str "given a name holding the base64 of a value whose length is a multiple of 3 → its redacted"
                " name has no padding, is still a field-name, and the header is kept without the value")
    (let [value54 (str value "0")
          b64     (.encodeToString (.withoutPadding (Base64/getEncoder)) (.getBytes ^String value54 "UTF-8"))
          relayed (response/relayed-headers (redact/redactor value54 token)
                                            {"Request-Id"                       ["req_FAKE"]
                                             (str "x-b64-" (str/lower-case b64)) ["1"]})
          echoed  (first (remove #{"request-id"} (keys relayed)))]
      (is (zero? (mod (count value54) 3)))
      (is (= 2 (count relayed)))
      (is (re-matches response/field-name echoed))
      (is (not (str/includes? echoed (str/lower-case (subs b64 0 40)))))))
  (testing "given an upstream name with a char a field-name cannot hold → the header is dropped"
    (is (= {"request-id" ["req_FAKE"]}
           (response/relayed-headers (redact/redactor value token)
                                     {"Request-Id" ["req_FAKE"] "x-bad/name" ["1"] "x-bad=name" ["2"]})))))

(deftest ^{:stratum 1} test-a-form-in-a-lowercased-header-name-is-redacted
  ;; HTTP/2 lowercases field names, so an echo of the mixed-case value in a
  ;; name arrives lowercased.
  (let [r       (redact/redactor value token)
        b64     (.encodeToString (.withoutPadding (Base64/getEncoder)) (.getBytes ^String value "UTF-8"))
        relayed (response/relayed-headers r {(str "x-echo-" (str/lower-case value)) ["1"]
                                             (str "x-b64-" (str/lower-case b64))   ["2"]})]
    (is (= #{"1" "2"} (set (map first (vals relayed)))))
    (doseq [n (keys relayed)]
      (is (not (str/includes? n (str/lower-case value))) n)
      (is (not (str/includes? n (str/lower-case (subs b64 0 40)))) n)))
  (testing "a value is still matched exactly"
    (let [r (redact/redactor value token)]
      (is (= (str "v=" token) (first (get (response/relayed-headers r {"x-v" [(str "v=" value)]}) "x-v"))))
      (is (= (str "v=" (str/lower-case value))
             (first (get (response/relayed-headers r {"x-v" [(str "v=" (str/lower-case value))]}) "x-v")))))))
