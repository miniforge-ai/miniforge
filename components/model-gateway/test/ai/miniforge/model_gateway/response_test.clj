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
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} value "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0")

(def ^{:stratum 0} token "FAKEtokenFAKEtokenFAKEtokenFAKEtokenFAKEtok")

(deftest ^{:stratum 0} test-plan-streams-only-uncoded-event-streams
  (let [sse {"content-type" ["text/event-stream; charset=utf-8"]}]
    (is (= {:mode :stream} (response/plan 200 sse)))
    (is (= {:mode :buffer :decoding :gzip}
           (response/plan 200 (assoc sse "Content-Encoding" ["gzip"]))))
    (is (= {:mode :buffer :decoding :identity}
           (response/plan 400 {"content-type" ["application/json"]})))))

(deftest ^{:stratum 0} test-plan-refuses-what-redaction-cannot-read
  (is (= {:refusal :response-partial} (response/plan 206 {})))
  (is (= {:refusal :upgrade-refused} (response/plan 101 {})))
  (doseq [coding ["br" "gzip, br" "compress"]]
    (is (= {:refusal :response-undecodable}
           (response/plan 200 {"content-encoding" [coding]}))
        coding)))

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
           "Connection"            ["x-hop"]
           "X-Hop"                 ["1"]
           (str "X-Echo-" value)   [(str "key=" value)]}))))
