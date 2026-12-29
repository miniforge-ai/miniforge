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
(ns ai.miniforge.sandbox-http.connection-test
  (:require
   [ai.miniforge.sandbox-http.connection :as connection]
   [ai.miniforge.sandbox-http.framing :as framing]
   [ai.miniforge.sandbox-http.local-test :as view]
   [ai.miniforge.sandbox-http.operator-test :as fixture]
   [clojure.test :refer [deftest is]]
   [slingshot.slingshot :refer [throw+]])
  (:import
   (java.net StandardProtocolFamily UnixDomainSocketAddress)
   (java.nio.channels Channels ServerSocketChannel SocketChannel)
   (java.nio.file Files LinkOption)
   (java.util.concurrent ScheduledThreadPoolExecutor)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fixture! [check!]
  (let [dir (.toRealPath (Files/createTempDirectory "s" (fixture/permissions "rwx------")) (make-array LinkOption 0))
        path (.resolve dir "s")
        file (.resolve dir "key")
        key (apply str (repeat 8 "a11ce224"))
        address (UnixDomainSocketAddress/of path)
        timer (doto (ScheduledThreadPoolExecutor. 1) (.setRemoveOnCancelPolicy true))
        fence (ReentrantLock.)
        calls (atom [])
        perform! (fn [command]
                   (is (.isHeldByCurrentThread fence))
                   (swap! calls conj command)
                   {:status 202 :operation-id (random-uuid)})
        settings! (fn []
                    (is (.isHeldByCurrentThread fence))
                    {:owner fixture/owner :path file :perform! perform!})]
    (try
      (Files/createFile file (fixture/permissions "rw-------"))
      (spit (.toFile file) key)
      (with-open [server (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
        (.bind server address)
        (with-open [client (SocketChannel/open address)
                    peer (.accept server)]
          (check! {:endpoint path :timer timer :fence fence :timeout-ms 5000
                   :request-limit 1024 :response-limit 1024 :settings! settings!}
                  (fixture/sign key (view/create-view)) client peer calls)))
      (finally
        (.shutdownNow timer)
        (doseq [p [path file dir]] (Files/deleteIfExists p))))))

(defn- ^{:stratum 0} write! [channel {:keys [target headers body]}]
  (let [out (Channels/newOutputStream channel)
        head (str "POST " target " HTTP/1.1\r\nHost: localhost\r\nContent-Length: " (alength ^bytes body) "\r\n"
                  (apply str (for [[k v] headers] (str k ": " v "\r\n"))) "\r\n")]
    (.write out (.getBytes head "US-ASCII"))
    (.write out ^bytes body)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} fence-through-delivery
  (doseq [authorized? [true false]]
    (fixture!
     (fn [{:keys [fence] :as config} request client peer calls]
       (let [send! framing/send!
             guarded (fn [& args]
                       (is (.isHeldByCurrentThread fence))
                       (apply send! args))]
         (write! client (if authorized? request (update request :headers conj ["IDEMPOTENCY-KEY" "duplicate"])))
         (with-redefs [framing/send! guarded]
           (is (true? (connection/serve-one! config peer))))
         (is (not (.isOpen peer)))
         (is (not (.isLocked fence)))
         (is (= (if authorized? [(fixture/enrolled-view (view/create-view))] []) @calls))
         (let [text (String. (.readNBytes (Channels/newInputStream client) 2048) "UTF-8")]
           (is (.startsWith text (if authorized? "HTTP/1.1 202 " "HTTP/1.1 401 ")))))))))

(deftest ^{:stratum 1} refuse-wrong-listener
  (fixture!
   (fn [config request client peer calls]
     (write! client request)
     (is (nil? (connection/serve-one! (update config :endpoint #(.resolveSibling % "other")) peer)))
     (is (not (.isOpen peer)))
     (is (empty? @calls)))))

(deftest ^{:stratum 1} malformed-before-authentication
  (fixture!
   (fn [config request client peer calls]
     (write! client (update request :headers conj ["Transfer-Encoding" "chunked"]))
     (is (true? (connection/serve-one! (assoc config :settings! (fn [] (is false))) peer)))
     (is (.startsWith (String. (.readNBytes (Channels/newInputStream client) 2048) "UTF-8") "HTTP/1.1 400 "))
     (is (empty? @calls)))))

(deftest ^{:stratum 1} disconnected-during-settings
  (fixture!
   (fn [{:keys [fence settings!] :as config} request client peer calls]
     (write! client request)
     (let [expired (assoc config :settings! (fn [] (.close peer) (settings!)))]
       (is (nil? (connection/serve-one! expired peer)))
       (is (empty? @calls))
       (is (not (.isLocked fence)))))))

(deftest ^{:stratum 1} loss-after-dispatch-does-not-resubmit
  (fixture!
   (fn [{:keys [fence settings! timer] :as config} request client peer calls]
     (write! client request)
     (let [lost! (fn []
                   (let [settings (settings!)]
                     (assoc settings :perform!
                            (fn [command]
                              (let [result ((:perform! settings) command)]
                                (.close peer)
                                result)))))]
       (is (nil? (connection/serve-one! (assoc config :settings! lost!) peer)))
       (is (= 1 (count @calls)))
       (is (not (.isLocked fence)))
       (is (empty? (.getQueue timer)))))))

(deftest ^{:stratum 1} handle-settings-failures-under-the-fence
  (doseq [scenario [:fault :interrupted :fatal]]
    (fixture!
     (fn [{:keys [fence timer] :as config} request client peer calls]
       (write! client request)
       (let [fail! (fn []
                     (case scenario
                       :fault (throw+ {:anomaly/type :fault :anomaly/message "private"})
                       :interrupted (throw (InterruptedException.))
                       :fatal (throw (AssertionError. "fatal"))))
             run! #(connection/serve-one! (assoc config :settings! fail!) peer)]
         (case scenario
           :fatal (is (thrown? AssertionError (run!)))
           :interrupted (let [result (run!)
                              interrupted? (Thread/interrupted)]
                          (is interrupted?)
                          (is (nil? result)))
           :fault (is (nil? (run!))))
         (is (not (.isOpen peer)))
         (is (not (.isLocked fence)))
         (is (empty? (.getQueue timer)))
         (is (empty? @calls)))))))

(deftest ^{:stratum 1} close-failure-cannot-hide-an-earlier-failure
  (doseq [scenario [:fatal :interrupted :success]]
    (fixture!
     (fn [{:keys [settings! fence timer] :as config} request client peer calls]
       (write! client request)
       (let [failure (AssertionError. "fatal")
             load! (fn []
                     (case scenario
                       :fatal (throw failure)
                       :interrupted (throw (InterruptedException.))
                       :success (settings!)))
             close! (fn [channel] (.close channel) (throw (java.io.IOException. "close")))
             run! #(connection/serve-one! (assoc config :settings! load!) peer)]
         (with-redefs-fn {#'connection/close-peer! close!}
           (fn []
             (case scenario
               :fatal (is (thrown-with-msg? AssertionError #"fatal" (run!)))
               :interrupted (let [result (run!)
                                  interrupted? (Thread/interrupted)]
                              (is interrupted?)
                              (is (nil? result)))
               :success (is (nil? (run!))))))
         (is (not (.isOpen peer)))
         (is (not (.isLocked fence)))
         (is (empty? (.getQueue timer)))
         (is (= (if (= :success scenario) 1 0) (count @calls))))))))

(deftest ^{:stratum 1} fatal-cleanup-preserves-primary-failure
  (doseq [primary [(AssertionError. "worker") (InterruptedException.) nil]]
    (fixture!
     (fn [{:keys [settings! fence timer] :as config} request client peer _]
       (write! client request)
       (let [fatal (AssertionError. "close")
             load! (fn [] (if primary (throw primary) (settings!)))
             close! (fn [channel] (.close channel) (throw fatal))
             run! #(connection/serve-one! (assoc config :settings! load!) peer)
             result (try (with-redefs-fn {#'connection/close-peer! close!} run!)
                         (catch AssertionError error error))
             interrupted? (Thread/interrupted)]
         (cond
           (nil? primary) (is (identical? fatal result))
           (instance? InterruptedException primary) (do (is (nil? result)) (is interrupted?))
           :else (is (identical? primary result)))
         (when primary (is (= [fatal] (vec (.getSuppressed ^Throwable primary)))))
         (is (not (.isOpen peer)))
         (is (not (.isLocked fence)))
         (is (empty? (.getQueue timer))))))))
