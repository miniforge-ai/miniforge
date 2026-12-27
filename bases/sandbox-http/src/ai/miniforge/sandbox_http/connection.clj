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
(ns ai.miniforge.sandbox-http.connection
  "API surface class 2. Serve one accepted private Unix-domain connection."
  (:require
   [ai.miniforge.sandbox-http.framing :as framing]
   [ai.miniforge.sandbox-http.handler :as handler]
   [ai.miniforge.sandbox-http.response :as response]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io BufferedInputStream)
   (java.net UnixDomainSocketAddress)
   (java.nio.channels Channels SocketChannel)
   (java.nio.file Path)
   (java.util.concurrent ScheduledThreadPoolExecutor TimeUnit)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} close-peer! [^SocketChannel peer]
  (.close peer))

(defn- ^{:stratum 0} with-release! [work! release!]
  ;; A recoverable cleanup failure invalidates a reply. Never let it replace
  ;; an exception still unwinding from the worker.
  (let [released? (volatile! false)
        result (try
                 (work!)
                 (finally
                   (try+
                     (release!)
                     (vreset! released? true)
                     (catch InterruptedException _ (.interrupt (Thread/currentThread)))
                     (catch handler/recoverable? _ nil))))]
    (when @released? result)))

(defn- ^{:stratum 0} valid? [config ^SocketChannel channel]
  (when (response/plain? config)
    (let [{:keys [endpoint timer fence timeout-ms request-limit response-limit settings!]} config]
      (and (instance? Path endpoint) (.isAbsolute ^Path endpoint)
           (.isConnected channel) (.isBlocking channel)
           (= (.getLocalAddress channel) (UnixDomainSocketAddress/of ^Path endpoint))
           (instance? ScheduledThreadPoolExecutor timer)
           (.getRemoveOnCancelPolicy ^ScheduledThreadPoolExecutor timer)
           (instance? ReentrantLock fence)
           (pos-int? timeout-ms) (<= timeout-ms Integer/MAX_VALUE)
           (pos-int? request-limit) (< request-limit Integer/MAX_VALUE)
           (pos-int? response-limit) (< response-limit Integer/MAX_VALUE)
           (fn? settings!)))))

(defn- ^{:stratum 0} protected-reply! [{:keys [request-limit settings!]} raw remaining]
  (when (pos? (remaining))
    (let [settings (settings!)
          perform! (when (response/plain? settings) (:perform! settings))]
      (when (and (fn? perform!) (pos? (remaining)))
        (handler/handle
         (assoc settings :limit request-limit
                :perform! (fn [command]
                            (when (pos? (remaining))
                              (perform! command))))
         raw)))))

(defn- ^{:stratum 0} deliver! [^SocketChannel channel remaining limit reply]
  (when (and reply (pos? (remaining)))
    (framing/send! limit (Channels/newOutputStream channel) reply)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exchange! [{:keys [request-limit response-limit ^ReentrantLock fence] :as config} channel remaining]
  (let [raw (framing/receive! request-limit (BufferedInputStream. (Channels/newInputStream channel)))]
    (if (int? raw)
      (deliver! channel remaining response-limit (response/empty-reply raw))
      (when (and (pos? (remaining)) (.tryLock fence (long (remaining)) TimeUnit/NANOSECONDS))
        (with-release!
          #(deliver! channel remaining response-limit (protected-reply! config raw remaining))
          #(.unlock fence))))))

(defn- ^{:stratum 1} timed! [{:keys [^ScheduledThreadPoolExecutor timer timeout-ms]} ^SocketChannel peer run!]
  (let [start (System/nanoTime)
        remaining #(if (and (.isOpen peer) (not (.isInterrupted (Thread/currentThread))))
                     (- (* timeout-ms 1000000) (- (System/nanoTime) start))
                     0)
        stop (.schedule timer ^Runnable (fn [] (.close peer)) (long timeout-ms) TimeUnit/MILLISECONDS)]
    (with-release! #(run! remaining) #(.cancel stop false))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} serve-one!
  "Consume and close a blocking connection accepted by the trusted listener.
   Serialize authentication, access checks and delivery with authority changes.
   Use a dedicated timer that removes cancelled tasks and a bounded worker pool. A timeout never
   cancels accepted work. Nil means delivery was not confirmed."
  [config channel]
  (when (instance? SocketChannel channel)
    (try+
      (with-release!
        #(when (valid? config channel) (timed! config channel (partial exchange! config channel)))
        #(close-peer! channel))
      (catch InterruptedException _ (.interrupt (Thread/currentThread)) nil)
      (catch handler/recoverable? _ nil))))
