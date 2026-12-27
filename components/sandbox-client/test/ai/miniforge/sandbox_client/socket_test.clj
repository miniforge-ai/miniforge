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
(ns ai.miniforge.sandbox-client.socket-test
  (:require
   [ai.miniforge.sandbox-client.interface :as client]
   [ai.miniforge.sandbox-client.interface.socket :as socket]
   [clojure.test :refer [deftest is]])
  (:import
   (java.net StandardProtocolFamily UnixDomainSocketAddress)
   (java.nio.channels Channels ServerSocketChannel)
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} signed []
  (client/request {:caller "test" :principal (random-uuid)}
                  (apply str (repeat 64 "a")) (Instant/now) 512 [:capabilities]))

(defn- ^{:stratum 0} fixture! [f]
  (let [dir (.toRealPath (Files/createTempDirectory "u" (make-array FileAttribute 0)) (make-array LinkOption 0))
        path (.resolve dir "s")]
    (try
      (with-open [srv (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
        (.bind srv (UnixDomainSocketAddress/of path))
        (f path srv))
      (finally (Files/deleteIfExists path) (Files/deleteIfExists dir)))))

(def ^{:stratum 0} header "HTTP/1.1 200 \r\nConnection: close\r\nContent-Type: application/json\r\nCache-Control: no-store\r\nContent-Length: ")

(defn- ^{:stratum 0} serve! [srv data]
  (future
    (with-open [socket (.accept srv)]
      (let [wire (String. (.readNBytes (Channels/newInputStream socket) 8193) "US-ASCII")]
        (.write (Channels/newOutputStream socket) (.getBytes data "UTF-8"))
        wire))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} signed-read
  (fixture!
   (fn [path srv]
     (let [capture (serve! srv (str header "2\r\n\r\n{}"))
           {:keys [status body]} (socket/exchange! path 5000 512 (signed))
           received (deref capture 1000 nil)]
       (is (= 200 status))
       (is (= "{}" (when body (String. body "UTF-8"))))
       (is (some? received))
       (when received
         (is (.startsWith received "GET /v1/capabilities HTTP/1.1\r\nHost: localhost\r\n"))
         (is (.contains received "X-Miniforge-Signature: "))
         (is (.endsWith received "\r\n\r\n")))))))

(deftest ^{:stratum 1} signed-write
  (fixture!
   (fn [path srv]
     (let [body "{\"version\":\"1.0\",\"arguments\":{\"confirm\":true},\"expectedRevision\":2}"
           request (client/request {:caller "test" :principal (random-uuid)}
                                   (apply str (repeat 64 "b")) (Instant/now) 512
                                   [:destroy "target" "opaque" (.getBytes body "UTF-8")])
           capture (serve! srv (str (.replace header "200" "202") "2\r\n\r\n{}"))
           result (socket/exchange! path 5000 512 request)
           wire (deref capture 2000 "")]
       (is (= 202 (:status result)))
       (is (.startsWith wire "POST /v1/environments/target/actions/destroy HTTP/1.1\r\n"))
       (is (.contains wire (str "Content-Length: " (count body) "\r\n")))
       (is (.endsWith wire (str "Idempotency-Key: opaque\r\n\r\n" body)))))))

(deftest ^{:stratum 1} reject-before-connect
  (fixture!
   (fn [path srv]
     (.configureBlocking srv false)
     (let [request (signed)]
       (doseq [bad [(assoc request :target "/v1/a\r\nExtra: injected")
                    (assoc-in request [:headers 0 1] "value\r\nInjected: value")
                    (update request :headers conj ["Host" "elsewhere"])
                    (assoc request :body (byte-array 513))
                    (assoc request :body (byte-array 1))
                    (assoc request :method "POST")
                    (assoc-in request [:headers 3 0] "X-Miniforge-Caller")
                    (update request :headers conj ["Idempotency-Key" "other"])
                    (assoc-in request [:headers 3 1] "missing")]]
         (is (nil? (socket/exchange! path 100 512 bad)))
         (is (nil? (.accept srv))))))))
