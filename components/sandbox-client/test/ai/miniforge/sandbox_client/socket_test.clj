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
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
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

(deftest ^{:stratum 1} fail-closed-on-bad-replies
  (fixture!
   (fn [path srv]
     (let [good (str header "2\r\n\r\n{}")]
       (doseq [bad ["" (str good good) (str good "x") (str header "3\r\n\r\n{}")
                    (str header "2\r\nContent-Length: 2\r\n\r\n{}")
                    (str header "2\r\nTransfer-Encoding: chunked\r\n\r\n{}")
                    (str header "02\r\n\r\n{}")
                    (.replace good "200" "302") (.replace good "application/json" "text/plain")
                    (.replace good "no-store" "public") (str header "4\r\n\r\nnull")]]
         (let [capture (serve! srv bad)]
           (is (nil? (socket/exchange! path 5000 3 (signed))))
           (is (string? (deref capture 2000 nil)))))))))

(deftest ^{:stratum 1} refuse-socket-alias
  (fixture!
   (fn [path srv]
     (let [link (.resolveSibling path "alias.sock")]
       (Files/createSymbolicLink link path (make-array FileAttribute 0))
       (try
         (.configureBlocking srv false)
         (is (nil? (socket/exchange! link 200 512 (signed))))
         (is (nil? (.accept srv)))
         (finally (Files/delete link)))))))

(deftest ^{:stratum 1} deadline-without-a-reply
  (fixture!
   (fn [path srv]
     (let [call (future (socket/exchange! path 250 512 (signed)))]
       (is (nil? (deref call 5000 :stalled)))
       (.configureBlocking srv false)
       (if-let [pending (.accept srv)] (.close pending) (is false "No deadline exercised"))))))

(deftest ^{:stratum 1} refuse-shared-directory
  (fixture!
   (fn [path srv]
     (let [dir (.getParent path)
           original (Files/getPosixFilePermissions dir (make-array LinkOption 0))]
       (try
         (.configureBlocking srv false)
         (Files/setPosixFilePermissions dir (PosixFilePermissions/fromString "rwxr-x---"))
         (is (nil? (socket/exchange! path 200 512 (signed))))
         (is (nil? (.accept srv)))
         (finally (Files/setPosixFilePermissions dir original)))))))

(deftest ^{:stratum 1} interrupted-before-connect
  (fixture!
   (fn [path srv]
     (.configureBlocking srv false)
     (let [request (signed)
           task (future
                  (let [thread (Thread/currentThread)]
                    (.interrupt thread)
                    (try
                      [(socket/exchange! path 5000 512 request) (.isInterrupted thread)]
                      (finally (Thread/interrupted)))))]
       (is (= [nil true] (deref task 5000 :stalled)))
       (is (nil? (.accept srv)))))))

(deftest ^{:stratum 1} preserve-interruption-during-read
  (fixture!
   (fn [path srv]
     (let [request (signed)
           call (promise)
           accept (future (.accept srv))
           worker (Thread. ^Runnable
                   (fn []
                     (let [reply (socket/exchange! path 10000 512 request)]
                       (deliver call [reply (.isInterrupted (Thread/currentThread))]))))]
       (.start worker)
       (if-let [connection (deref accept 5000 nil)]
         (with-open [peer connection]
           ;; Wait for the complete request before interrupting the reader.
           (is (pos? (alength (.readNBytes (Channels/newInputStream peer) 8193))))
           (.interrupt worker)
           (is (= [nil true] (deref call 5000 :stalled))))
         (is false "No client connected"))))))

(deftest ^{:stratum 1} trust-process-owner-instead-of-display-name
  (fixture!
   (fn [path srv]
     (let [capture (serve! srv (str header "2\r\n\r\n{}"))
           request (signed)
           original (System/getProperty "user.name")
           answer (try
                    (System/setProperty "user.name" (str (random-uuid)))
                    (socket/exchange! path 5000 512 request)
                    (finally
                      (if original (System/setProperty "user.name" original) (System/clearProperty "user.name"))))]
       (is (= 200 (:status answer)))
       (is (string? (deref capture 2000 nil)))))))

(deftest ^{:stratum 1} refuse-replaceable-ancestor
  (fixture!
   (fn [path _]
     (let [parent (Files/createDirectory (.resolveSibling path "p") (make-array FileAttribute 0))
           inner (Files/createDirectory (.resolve parent "inner") (make-array FileAttribute 0))
           target (.resolve inner "s")
           alias (.resolve parent "link")
           original (Files/getPosixFilePermissions parent (make-array LinkOption 0))]
       (try
         (Files/setPosixFilePermissions inner (PosixFilePermissions/fromString "rwx------"))
         (Files/createSymbolicLink alias inner (make-array FileAttribute 0))
         (with-open [other (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
           (.bind other (UnixDomainSocketAddress/of target))
           (.configureBlocking other false)
           (is (nil? (socket/exchange! (.resolve alias "s") 250 512 (signed))))
           (is (nil? (.accept other)))
           (Files/setPosixFilePermissions parent (PosixFilePermissions/fromString "rwxrwx---"))
           (is (nil? (socket/exchange! target 250 512 (signed))))
           (is (nil? (.accept other))))
         (finally
           (Files/setPosixFilePermissions parent original)
           (doseq [p [alias target inner parent]] (Files/deleteIfExists p))))))))
