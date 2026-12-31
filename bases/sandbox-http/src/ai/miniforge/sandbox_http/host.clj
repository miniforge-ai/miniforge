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
(ns ai.miniforge.sandbox-http.host
  "API surface class 2. Synchronous private listener with one active connection."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.connection :as connection]
   [ai.miniforge.sandbox-http.listener :as listener]
   [ai.miniforge.sandbox-http.response :as response])
  (:import
   (java.nio.channels SelectionKey Selector ServerSocketChannel)
   (java.nio.file Path)
   (java.util.concurrent ScheduledThreadPoolExecutor TimeUnit)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} valid? [{:keys [endpoint fence installation! state! ready! timeout-ms request-limit response-limit]}]
  (and (instance? Path endpoint) (instance? ReentrantLock fence)
       (every? fn? [installation! state! ready!])
       (pos-int? timeout-ms) (<= timeout-ms 30000)
       (every? #(and (pos-int? %) (<= % 8388608)) [request-limit response-limit])))

(defn- ^{:stratum 0} start! [{:keys [^ReentrantLock fence state! installation! ready!]}]
  (when (and (= :serve (state!)) (.tryLock fence))
    (try
      (let [installation (installation!)]
        (when (and (capabilities/settings installation)
                   (true? ((:current? installation) (:owner installation)))
                   (= :serve (state!)) (not (.isInterrupted (Thread/currentThread))) (true? (ready!)))
          (select-keys installation [:owner :target :path])))
      (finally (.unlock fence)))))

(defn- ^{:stratum 0} accept! [config ^ServerSocketChannel server ^Selector selector]
  (when (pos? (.select selector 100))
    (.clear (.selectedKeys selector))
    (when (and (not (.isInterrupted (Thread/currentThread))) (= :serve ((:state! config))))
      (when-let [peer (.accept server)]
        (connection/serve-one! config peer)))))

(defn- ^{:stratum 0} stop! [^ScheduledThreadPoolExecutor timer drained]
  (.shutdownNow timer)
  (when-not (.awaitTermination timer 5 TimeUnit/SECONDS)
    (vreset! drained nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} listen! [{:keys [state! installation!] :as config} ^ServerSocketChannel server ^Selector selector drained]
  (.configureBlocking server false)
  (.register server selector SelectionKey/OP_ACCEPT)
  (when-let [pin (start! config)]
    (let [settings (fn []
                     (when (= :serve (state!))
                       (let [current (installation!)]
                         (when (and (response/plain? current) (= pin (select-keys current [:owner :target :path])))
                           (capabilities/settings current)))))
          active (assoc config :settings! settings)]
      (loop []
        (when-not (.isInterrupted (Thread/currentThread))
          (case (state!)
            :serve (do (accept! active server selector) (recur))
            :drain (vreset! drained true)
            nil))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} serve!
  "Serve a protected Unix socket on this thread. The host reserves the
   pathname, protects ancestors and supplies bounded callbacks. Publish
   readiness only after checking installation and enrollment in installation!.
   Use the same authority fence for state changes and request handling.
   Move state from :serve to :drain once. Finish any admitted request
   before returning. True confirms listener shutdown only."
  [config]
  (when (and (response/plain? config) (valid? config))
    (listener/run-bound!
     (:endpoint config) 16
     (fn [server]
       (let [timer (ScheduledThreadPoolExecutor. 1)
             drained (volatile! nil)]
         (cleanup/finish!
          (fn []
            (.setRemoveOnCancelPolicy timer true)
            (let [selector (Selector/open)]
              (cleanup/finish!
               #(listen! (assoc config :timer timer) server selector drained)
               #(.close selector))))
          #(stop! timer drained))
         @drained)))))

(comment (serve! {}))
