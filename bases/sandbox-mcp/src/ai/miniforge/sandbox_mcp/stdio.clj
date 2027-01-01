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
(ns ai.miniforge.sandbox-mcp.stdio
  "API surface class 2. One bounded JSON-RPC stream per authenticated Sandbox agent."
  (:require
   [ai.miniforge.sandbox-mcp.session :as session]
   [cheshire.core :as json]
   [cheshire.factory :as factory])
  (:import (java.io ByteArrayOutputStream InputStream OutputStream PrintStream StringReader)
           (java.nio ByteBuffer)
           (java.nio.charset StandardCharsets)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} strict
  (factory/make-json-factory {:strict-duplicate-detection true :allow-unquoted-control-chars false}))

(defn- ^{:stratum 0} stopped []
  (if (.isInterrupted (Thread/currentThread)) :interrupted :disconnected))

(defn- ^{:stratum 0} frame! [^InputStream input]
  (let [buf (ByteArrayOutputStream.)]
    (loop []
      (let [b (.read input)]
        (cond
          (= b -1) (if (zero? (.size buf)) :eof :invalid-frame)
          (= b 10) (.toByteArray buf)
          (= 65536 (.size buf)) :invalid-frame
          :else (do (.write buf (int b)) (recur)))))))

(defn- ^{:stratum 0} bounded? [^String line]
  ;; Bound all containers before invoking the recursive parser.
  (loop [i 0 quoted? false containers 0]
    (let [c (when (< i (.length line)) (.charAt line i))]
      (cond
        (> containers 64) false
        (nil? c) true
        (and quoted? (= c \\)) (recur (min (.length line) (+ i 2)) true containers)
        (= c \") (recur (inc i) (not quoted?) containers)
        (and (not quoted?) (#{\[ \{} c)) (recur (inc i) false (inc containers))
        :else (recur (inc i) quoted? containers)))))

(defn- ^{:stratum 0} send! [^OutputStream out reply live?]
  (let [data (.getBytes (str (json/generate-string reply) "\n") StandardCharsets/UTF_8)]
    (when (and (<= (alength data) 262144) (live?))
      (.write out data 0 (alength data))
      (.flush out)
      (not (or (and (instance? PrintStream out) (.checkError ^PrintStream out)) (.isInterrupted (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} decode [data]
  (try
    (let [line (str (.decode (.newDecoder StandardCharsets/UTF_8) (ByteBuffer/wrap data)))]
      (if (bounded? line)
        (binding [factory/*json-factory* strict]
          (with-open [reader (StringReader. line)]
            (let [values (take 2 (json/parsed-seq reader false))]
              (if (= 1 (count values)) (first values) :parse-error))))
        :invalid-frame))
    (catch Exception _ :parse-error)))

(defn- ^{:stratum 1} deliver! [out handle! message current?]
  (let [live? #(and (not (.isInterrupted (Thread/currentThread))) (true? (current?)) (not (.isInterrupted (Thread/currentThread))))]
    (when (live?)
      (let [reply (if (= :parse-error message)
                    {:jsonrpc "2.0" :id nil :error {:code -32700 :message "parse_error"}}
                    (handle! message))]
        (if (nil? reply) (live?) (send! out reply live?))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} serve!
  "Trusted host only. Authenticate the holder before opening each stream.
   Provide a client as in session/open and a synchronous (guard! holder body!)
   that runs (body! current?) once under the authority lock and returns its
   boolean result. Check live delegation and session in current?. Bound all
   waits independently and close host-owned streams on return. Never replay."
  [holder client! guard! input output]
  (let [valid? (and (fn? guard!) (instance? InputStream input) (instance? OutputStream output))
        handle! (when valid? (session/open holder client!))]
    (try
      (loop []
        (let [data (cond
                     (nil? handle!) :refused
                     (.isInterrupted (Thread/currentThread)) :interrupted
                     :else (frame! input))
              message (if (keyword? data) data (decode data))]
          (cond
            (#{:refused :interrupted :eof :invalid-frame} message) message
            (true? (guard! holder (partial deliver! output handle! message))) (recur)
            :else (stopped))))
      (catch InterruptedException _ (.interrupt (Thread/currentThread)) :interrupted)
      (catch Exception error
        ;; Babashka cannot import InterruptedIOException. Its timeout subclasses are ordinary disconnects.
        (when (= "java.io.InterruptedIOException" (.getName (class error)))
          (.interrupt (Thread/currentThread)))
        (stopped)))))

(comment (serve! nil nil nil nil nil))
