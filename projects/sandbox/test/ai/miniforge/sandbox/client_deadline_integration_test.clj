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
(ns ai.miniforge.sandbox.client-deadline-integration-test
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

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} deadline-without-a-reply
  (fixture!
   (fn [path srv]
     (let [request (signed)
           start (System/nanoTime)
           call (future (socket/exchange! path 250 512 request))]
       (is (nil? (deref call 5000 :stalled)))
       (is (>= (- (System/nanoTime) start) 250000000))
       (.configureBlocking srv false)
       (if-let [pending (.accept srv)]
         (with-open [peer pending]
           (let [wire (String. (.readNBytes (Channels/newInputStream peer) 8193) "US-ASCII")]
             (is (.startsWith wire "GET /v1/capabilities HTTP/1.1\r\n"))
             (is (.endsWith wire "\r\n\r\n"))))
         (is false "No deadline exercised"))
       (is (nil? (.accept srv)))))))
