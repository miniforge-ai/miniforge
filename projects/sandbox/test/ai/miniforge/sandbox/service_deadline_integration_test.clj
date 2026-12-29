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
   [ai.miniforge.sandbox-client.interface :as client]
   [ai.miniforge.sandbox-http.connection :as connection]
   [clojure.test :refer [deftest is]])
  (:import
   (java.net StandardProtocolFamily StandardSocketOptions UnixDomainSocketAddress)
   (java.nio.channels Channels ServerSocketChannel SocketChannel)
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.time Instant)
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

(defn- ^{:stratum 0} send-read! [channel principal secret]
  (let [{:keys [target headers]} (client/request {:caller "operator" :principal principal}
                                                 secret (Instant/now) 1024 [:capabilities])
        head (str "GET " target " HTTP/1.1\r\nHost: localhost\r\n"
                  (apply str (for [[k v] headers] (str k ": " v "\r\n"))) "\r\n")]
    (.write (Channels/newOutputStream channel) (.getBytes head "US-ASCII"))))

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

(deftest ^{:stratum 1} non-reading-client-cannot-hold-authority
  (let [dir (.toRealPath (Files/createTempDirectory "s" (make-array FileAttribute 0)) (make-array LinkOption 0))
        path (.resolve dir "s")
        address (UnixDomainSocketAddress/of path)
        key (.resolve dir "key")
        secret (apply str (repeat 8 "a11ce224"))
        tenant (random-uuid)
        principal (random-uuid)
        owner {:identity/caller "operator"
               :identity/tenant {:tenant/id tenant :tenant/kind :operator
                                 :tenant/display-name "Example" :tenant/created-at #inst "2026"}
               :identity/principal {:principal/id principal :principal/tenant-id tenant
                                    :principal/kind :human :principal/display-name "Owner"}}
        timer (doto (ScheduledThreadPoolExecutor. 1) (.setRemoveOnCancelPolicy true))
        fence (ReentrantLock.)
        calls (atom [])
        data (.repeat "a" 1048576)
        perform! (fn [cmd]
                   (swap! calls conj [cmd (.isHeldByCurrentThread fence)])
                   {:status 200 :projection {:value data}})
        config {:endpoint path :timer timer :fence fence :timeout-ms 1000
                :request-limit 1024 :response-limit 2097152
                :settings! (fn [] {:owner owner :path key :perform! perform!})}]
    (try
      (Files/createFile key (into-array FileAttribute
                                        [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))
      (spit (.toFile key) secret)
      (with-open [server (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
        (.bind server address)
        (with-open [channel (SocketChannel/open address)
                    peer (.accept server)]
          (.setOption peer StandardSocketOptions/SO_SNDBUF (int 8192))
          (is (< (.getOption peer StandardSocketOptions/SO_SNDBUF) (count data)))
          (send-read! channel principal secret)
          (let [start (System/nanoTime)
                task (future (connection/serve-one! config peer))]
            (is (nil? (deref task 8000 :stalled)))
            (is (>= (- (System/nanoTime) start) 1000000000))
            (is (not (.isOpen peer)))
            (is (not (.isLocked fence)))
            (is (= [[{:principal principal :caller "operator" :tenant tenant
                      :read {:path "/v1/capabilities"}} true]] @calls))
            ;; Read only after the worker exits. Require an actual partial 200 reply.
            (when (not (.isOpen peer))
              (let [wire (.readNBytes (Channels/newInputStream channel) 2097152)]
                (is (< (alength wire) (count data)))
                (is (.contains (String. wire "US-ASCII") "Content-Length: 1048588\r\n\r\n"))
                (is (.startsWith (String. wire "US-ASCII") "HTTP/1.1 200 ")))))))
      (finally
        (.shutdownNow timer)
        (doseq [p [key path dir]] (Files/deleteIfExists p))))))
