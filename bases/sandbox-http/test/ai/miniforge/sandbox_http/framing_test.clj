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
(ns ai.miniforge.sandbox-http.framing-test
  (:require
   [ai.miniforge.sandbox-http.framing :as framing]
   [ai.miniforge.sandbox-http.local-test :as fixture]
   [clojure.test :refer [deftest is]])
  (:import (java.io ByteArrayInputStream InputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} start "POST /v1/environments HTTP/1.1\r\nHost: localhost\r\n")

(defn- ^{:stratum 0} stream [^String wire]
  (ByteArrayInputStream. (.getBytes wire "UTF-8")))

(deftest ^{:stratum 0} one-bounded-handler-reply
  (let [body (.getBytes "{\"note\":\"π\"}" "UTF-8")
        headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
        response {:status 200 :headers headers :body body}
        send! (fn [limit value]
                (let [out (java.io.ByteArrayOutputStream.)]
                  (framing/send! limit out value)
                  (.toString out "UTF-8")))]
    (is (= (str "HTTP/1.1 200 \r\nConnection: close\r\nContent-Type: application/json\r\n"
                "Cache-Control: no-store\r\nContent-Length: 13\r\n\r\n{\"note\":\"π\"}")
           (send! 13 response)))
    (is (= "" (send! 12 response)))
    (doseq [bad [(assoc response :status 302) (assoc response :status "200\r\n")
                 (assoc response :body "private") (assoc response :debug true)
                 (assoc-in response [:headers "Cookie"] "private")]]
      (is (= "" (send! 4096 bad))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} parse [text]
  (framing/receive! 4 (stream text)))

(deftest ^{:stratum 1} preserve-duplicates-for-the-request-reader
  (let [{:keys [headers body] :as raw} (fixture/create-view)
        prefix (str start "Content-Length: " (alength ^bytes body) "\r\n"
                    (apply str (for [[k v] headers] (str k ": " v "\r\n"))))
        read! (fn [extra]
                (let [wire (str prefix extra "\r\n" (String. ^bytes body "UTF-8"))
                      captured (framing/receive! 4096 (stream wire))]
                  (fixture/receive (update captured :body #(.readAllBytes ^InputStream %)))))]
    (is (= (fixture/receive raw) (read! "")))
    (doseq [[k v] headers]
      (is (= 401 (read! (str (.toUpperCase ^String k java.util.Locale/ROOT) ": " v "\r\n")))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} one-message-only
  (let [wire (str start "Content-Length: 4\r\nConnection: close\r\n"
                  "X-Test: A\r\nx-test:\tB \r\n\r\n[π]rest")
        input (stream wire)
        {:keys [method target headers body]} (framing/receive! 4 input)]
    (is (= "POST" method))
    (is (= "/v1/environments" target))
    (is (= [["Host" "localhost"] ["Content-Length" "4"] ["Connection" "close"]
            ["X-Test" "A"] ["x-test" "B"]] headers))
    (is (= 4 (.available input)))
    (is (= "[π]" (when body (String. (.readAllBytes ^InputStream body) "UTF-8")))))
  (let [target "/v1/operations/id/events?cursor=abc_DE"
        request (parse (str "GET " target " HTTP/1.1\r\nhOST: LOCALHOST\r\n\r\n"))]
    (is (= "GET" (:method request)))
    (is (= target (:target request)))
    (is (= -1 (some-> ^InputStream (:body request) .read)))))

(deftest ^{:stratum 2} bounded-before-reading-the-body
  (let [input (stream (str start "Content-Length: 5\r\n\r\n12345"))]
    (is (= 413 (framing/receive! 4 input)))
    (is (= 5 (.available input))))
  (is (= 400 (parse (str start "Content-Length: 4\r\n\r\n123"))))
  (is (= 400 (parse (str start "Content-Length: 1\r\n"))))
  (is (= 400 (parse (str start "X-Test: " (apply str (repeat 8192 "a")) "\r\nContent-Length: 2\r\n\r\n{}")))))

(deftest ^{:stratum 2} reject-ambiguous-or-unsupported-input
  (doseq [field ["Host: localhost" "HOST: other" "Content-Length: 2" "content-length: 3"
                 "Transfer-Encoding: chunked" "tRaNsFeR-eNcoDing: identity" "Trailer: Test"
                 "Upgrade: websocket" "Expect: 100-continue" "Connection: keep-alive"
                 "Connection: x-miniforge-signature" "Origin: https://example.org"
                 " X-Test: folded" "X-Test : space" "X: a\nb" "X: a\rb" "X: a\u0000" "X: π"]]
    (is (= 400 (parse (str start field "\r\nContent-Length: 2\r\n\r\n{}"))) field))
  (doseq [width ["+2" "-1" "02" "2,2" "" "9999999999999999999999999"]]
    (is (= 400 (parse (str start "Content-Length: " width "\r\n\r\n{}")))))
  (doseq [suffix ["GET /v1/test HTTP/1.1\r\n" "GET /v1/test HTTP/1.1\r\nHost: other\r\n"
                  "GET /v1/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 2\r\n"
                  "GET /v1/test HTTP/1.0\r\nHost: localhost\r\n"
                  "GET http://localhost/v1/test HTTP/1.1\r\nHost: localhost\r\n" start]]
    (is (= 400 (parse (str suffix "\r\n{}"))))))

(deftest ^{:stratum 2} exact-header-limit
  (let [prefix "GET /v1/definitions HTTP/1.1\r\nHost: localhost\r\nPadding: "
        wire #(str prefix (apply str (repeat (- % (count prefix) 4) "x")) "\r\n\r\n")]
    (is (= "/v1/definitions" (:target (parse (wire 8192)))))
    (is (= 400 (parse (wire 8193))))))
