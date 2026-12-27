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
(ns ai.miniforge.sandbox.service-deadline-integration-test
  (:require
   [ai.miniforge.sandbox-http.connection :as connection]
   [clojure.test :refer [deftest is]])
  (:import
   (java.net StandardProtocolFamily UnixDomainSocketAddress)
   (java.nio.channels Channels ServerSocketChannel SocketChannel)
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute)
   (java.util.concurrent ScheduledThreadPoolExecutor)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} wait-for-expiry! [config client peer blocked?]
  (let [fence (:fence config)]
    (when blocked?
      (.write (Channels/newOutputStream client) (.getBytes "GET /v1/capabilities HTTP/1.1\r\nHost: localhost\r\n\r\n" "US-ASCII"))
      (.lock fence))
    (try
      (let [start (System/nanoTime)
            task (future (connection/serve-one! config peer))]
        (is (nil? (deref task 5000 :stalled)))
        (is (>= (- (System/nanoTime) start) 200000000))
        (is (not (.isOpen peer)))
        (is (empty? (.getQueue (:timer config)))))
      (finally (when blocked? (.unlock fence))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} expiry-while-waiting
  (doseq [blocked? [true false]]
    (let [dir (.toRealPath (Files/createTempDirectory "s" (make-array FileAttribute 0)) (make-array LinkOption 0))
          path (.resolve dir "s")
          address (UnixDomainSocketAddress/of path)
          timer (doto (ScheduledThreadPoolExecutor. 1) (.setRemoveOnCancelPolicy true))
          calls (atom 0)
          config {:endpoint path :timer timer :fence (ReentrantLock.) :timeout-ms 200
                  :request-limit 1024 :response-limit 1024 :settings! #(swap! calls inc)}]
      (try
        (with-open [server (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
          (.bind server address)
          (with-open [client (SocketChannel/open address)
                      peer (.accept server)]
            (wait-for-expiry! config client peer blocked?)
            (is (zero? @calls))))
        (finally
          (.shutdownNow timer)
          (doseq [p [path dir]] (Files/deleteIfExists p)))))))
