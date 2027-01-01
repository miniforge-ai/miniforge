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
(ns ai.miniforge.sandbox-mcp.stdio-test
  (:require
   [ai.miniforge.sandbox-mcp.stdio :as stdio]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import (java.io ByteArrayInputStream ByteArrayOutputStream IOException OutputStream PipedInputStream PipedOutputStream PrintStream)
           (java.net SocketTimeoutException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} hello
  (str (json/generate-string {"jsonrpc" "2.0" "id" 1 "method" "initialize"
                              "params" {"protocolVersion" "2025-06-18" "capabilities" {}
                                        "clientInfo" {"name" "試験" "version" "1"}}}) "\r\n"
       (json/generate-string {"jsonrpc" "2.0" "method" "notifications/initialized"}) "\n"))

(def ^{:private true :stratum 0} catalog
  (str (json/generate-string {"jsonrpc" "2.0" "id" 2 "method" "tools/call"
                              "params" {"name" "sandbox_list_definitions"}}) "\n"))

(defn- ^{:stratum 0} holder []
  {:kind :agent-instance :principal (random-uuid) :session (random-uuid)})

(defn- ^{:stratum 0} input [s]
  (ByteArrayInputStream. (.getBytes ^String s "UTF-8")))

(defn- ^{:stratum 0} authorized! [_ body!]
  (body! (constantly true)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exchange! [holder client! stream]
  (let [out (ByteArrayOutputStream.)
        result (stdio/serve! holder client! authorized! stream out)
        body (.toString out "UTF-8")]
    (is (or (empty? body) (str/ends-with? body "\n")))
    [result (mapv json/parse-string (remove empty? (str/split-lines body)))]))

(deftest ^{:stratum 1} failed-output-ends-the-session
  (let [calls (atom 0)
        client! (fn [& _] (swap! calls inc))
        broken (proxy [OutputStream] [] (write [& _] (throw (IOException. "closed"))))]
    (doseq [sink [broken (PrintStream. broken)]]
      (is (= :disconnected (stdio/serve! (holder) client! authorized! (input (str hello catalog)) sink))))
    (is (zero? @calls))))

(deftest ^{:stratum 1} stop-on-lost-authority
  (let [live (atom true)
        guard! (fn [_ body!] (body! #(deref live)))
        encode json/generate-string
        out (ByteArrayOutputStream.)
        stream (input (str hello catalog))]
    (with-redefs [json/generate-string (fn [reply] (reset! live false) (encode reply))]
      (is (= :disconnected (stdio/serve! (holder) identity guard! stream out))))
    (is (zero? (.size out)))
    (is (= :disconnected (stdio/serve! (holder) identity (fn [& _] (throw (ex-info "private" {}))) stream out)))
    (is (zero? (.size out)))))

(deftest ^{:stratum 1} interrupted-host
  (let [guard! (fn [& _] (throw (InterruptedException.)))
        out (ByteArrayOutputStream.)]
    (let [result (stdio/serve! (holder) identity guard! (input hello) out)
          interrupted (Thread/interrupted)]
      (is (= :interrupted result))
      (is interrupted))
    (is (zero? (.size out)))))

(deftest ^{:stratum 1} client-interrupt-stops-delivery
  (doseq [error [(InterruptedException.) (ex-info "client" {} (InterruptedException.))]]
    (let [out (ByteArrayOutputStream.)
          stream (input (str hello catalog catalog))
          client! (fn [& _] (throw error))]
      (try
        (let [end (stdio/serve! (holder) client! authorized! stream out)
              interrupted (Thread/interrupted)]
          (is (= :interrupted end))
          (is interrupted)
          (is (= (count catalog) (.available stream)))
          (is (= 1 (count (str/split-lines (.toString out "UTF-8"))))))
        (finally (Thread/interrupted))))))

(deftest ^{:stratum 1} blocked-read-preserves-interruption
  (doseq [client? [false true]]
    (with-open [in (PipedInputStream.) source (PipedOutputStream. in)]
      (let [out (ByteArrayOutputStream.)
            stream (if client? (input (str hello catalog catalog)) in)
            started (atom false)
            client! (fn [& _] (when (compare-and-set! started false true) (.read in) (.read in)))
            done (promise)
            worker (Thread. (fn []
                              (let [end (stdio/serve! (holder) client! authorized! stream out)]
                                (deliver done [end (Thread/interrupted)]))))]
        (.write source (int 32))
        (.start worker)
        (try
          (loop [remaining 500]
            (when (and (pos? remaining) (or (pos? (.available in))
                                            (not= "TIMED_WAITING" (str (.getState worker)))))
              (Thread/sleep 10)
              (recur (dec remaining))))
          (is (zero? (.available in)))
          (is (= client? @started))
          (.interrupt worker)
          (is (= [:interrupted true] (deref done 5000 :timeout)))
          (is (= (if client? 1 0) (count (remove empty? (str/split-lines (.toString out "UTF-8"))))))
          (is (= (if client? (count catalog) 0) (.available stream)))
          (finally (.interrupt worker) (.close source) (.join worker 5000)))
        (is (not (.isAlive worker)))))))

(deftest ^{:stratum 1} socket-timeout-is-a-disconnect
  (let [sink (proxy [OutputStream] [] (write [& _] (throw (SocketTimeoutException.))))]
    (try
      (let [end (stdio/serve! (holder) identity authorized! (input hello) sink)
            interrupted (Thread/interrupted)]
        (is (= :disconnected end))
        (is (not interrupted)))
      (finally (Thread/interrupted)))))

(deftest ^{:stratum 1} revoke-before-delivery
  (let [actor (holder)
        active? (atom true)
        calls (atom [])
        client! (fn [who cmd]
                  (swap! calls conj [who cmd])
                  (reset! active? false)
                  {:outcome :read :value {"definitions" []}})
        guard! (fn [who body!] (and (= who actor) (body! #(deref active?))))
        stream (input (str hello catalog catalog))
        out (ByteArrayOutputStream.)]
    (is (= :refused (stdio/serve! actor client! nil stream out)))
    (is (= :disconnected (stdio/serve! actor client! guard! stream out)))
    (is (= [[actor [:catalog]]] @calls))
    (is (= 1 (count (str/split-lines (.toString out "UTF-8")))))
    (is (= (count catalog) (.available stream)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} client-timeout-is-a-service-failure
  (let [client! (fn [& _] (throw (SocketTimeoutException.)))]
    (try
      (let [[end rows] (exchange! (holder) client! (input (str hello catalog)))
            interrupted (Thread/interrupted)]
        (is (= :eof end))
        (is (= -32603 (get-in rows [1 "error" "code"])))
        (is (not interrupted)))
      (finally (Thread/interrupted)))))

(deftest ^{:stratum 2} each-stream-requires-its-own-session
  (let [actor (holder)
        calls (atom [])
        client! (fn [holder cmd]
                  (swap! calls conj [holder cmd])
                  {:outcome :read :value {"definitions" []}})
        [end rows] (exchange! actor client! (input (str hello catalog)))]
    (is (= :eof end))
    (is (= [1 2] (mapv #(get % "id") rows)))
    (is (= "read" (get-in rows [1 "result" "structuredContent" "outcome"])))
    (is (= -32600 (get-in (exchange! actor client! (input catalog)) [1 0 "error" "code"])))
    (is (= [:refused []] (exchange! (assoc actor :kind :human) client! (input (str hello catalog)))))
    (is (= [[actor [:catalog]]] @calls))))

(deftest ^{:stratum 2} reject-bad-frames-before-dispatch
  (let [calls (atom 0)
        client! (fn [& _] (swap! calls inc))
        duplicate (str/replace catalog "\"name\":" "\"name\":\"invalid\",\"name\":")
        malformed (str hello duplicate (str/trim catalog) " null\n" "[]\n" "{not-json}\n")
        [end rows] (exchange! (holder) client! (input malformed))]
    (is (= :eof end))
    (is (= [-32700 -32700 -32600 -32700] (mapv #(get-in % ["error" "code"]) (rest rows))))
    (is (every? #(nil? (get % "id")) (rest rows)))
    (is (= -32700 (get-in (exchange! (holder) client! (ByteArrayInputStream. (byte-array [-1 10]))) [1 0 "error" "code"])))
    (doseq [bad [(str (apply str (repeat 65537 " ")) catalog) (str/trim catalog)
                 (str (apply str (repeat 1024 "[")) "\n" catalog)]]
      (is (= :invalid-frame (first (exchange! (holder) client! (input (str hello bad)))))))
    (is (zero? @calls))))

(comment (each-stream-requires-its-own-session))
