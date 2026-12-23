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
(ns catalog-lint
  "Transport for the existing pinned bb stratum command. No caller paths, flags or environment cross the socket."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.edn :as edn])
  (:import [java.io DataInputStream DataOutputStream]
           [java.lang ProcessHandle]
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio ByteBuffer]
           [java.nio.channels Channels ServerSocketChannel SocketChannel]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pin "ccde3a1182a3c68e6579a10bcc18506db3a5e469")

(def ^{:stratum 0} deadline-ms 30000)

(defn ^{:stratum 0} client-status [request]
  (try (request) (catch Exception _ 2)))

(defn ^{:stratum 0} execute! [opts & command]
  (let [child (apply p/process opts command)
        ^Process proc (:proc child)]
    (try
      @child
      (finally
        ;; The caller interrupts this thread once. Stop descendants first so
        ;; their parent can reap them, then reap the direct child ourselves.
        (when (.isAlive proc)
          (let [interrupted (Thread/interrupted)]
            (try
              (with-open [stream (.descendants proc)]
                (let [children (vec (iterator-seq (.iterator stream)))]
                  (doseq [^ProcessHandle handle (rseq children)] (.destroyForcibly handle))
                  (when (seq children) (.waitFor proc 500 java.util.concurrent.TimeUnit/MILLISECONDS))
                  (doseq [^ProcessHandle handle children :when (.isAlive handle)]
                    (.get (.onExit handle) 1 java.util.concurrent.TimeUnit/SECONDS))))
              (finally
                (.destroyForcibly proc)
                (.waitFor proc)
                (when interrupted (.interrupt (Thread/currentThread)))))))))))

(defn ^{:stratum 0} with-thread! [task run]
  (let [thread (Thread. ^Runnable (bound-fn [] (try (task) (catch Exception _ nil))))]
    (.start thread)
    (try (run thread)
         (finally
           (.interrupt thread)
           ;; Shutdown can coincide with the request deadline. Join through
           ;; either interruption so cleanup finishes before the next accept.
           (let [interrupted (volatile! (Thread/interrupted))]
             (while (.isAlive thread)
               (try (.join thread) (catch InterruptedException _ (vreset! interrupted true))))
             (when @interrupted (.interrupt (Thread/currentThread))))))))

(defn ^{:stratum 0} check! [ok]
  (when-not ok (throw (ex-info (str :catalog/invalid-lint-request) {}))))

(defn ^{:stratum 0} receive! [socket]
  (let [in (DataInputStream. (Channels/newInputStream socket))
        size (.readInt in)]
    (when-not (<= 1 size 4194304) (throw (ex-info (str :catalog/lint-size) {})))
    (let [data (byte-array size)]
      (.readFully in data)
      ;; Both peers use the same encoder. Reject invalid UTF-8 and trailing
      ;; data, including a second value following a valid request.
      (let [decoder (.newDecoder java.nio.charset.StandardCharsets/UTF_8)
            body (str (.decode decoder (ByteBuffer/wrap data)))
            value (json/parse-string-strict body)]
        (when-not (= body (json/generate-string value))
          (throw (ex-info (str :catalog/invalid-lint-frame) {})))
        value))))

(defn ^{:stratum 0} send! [socket value]
  (let [out (DataOutputStream. (Channels/newOutputStream socket))
        data (.getBytes (json/generate-string value) "UTF-8")]
    (.writeInt out (alength data))
    (.write out data)
    (.flush out)))

(defn ^{:stratum 0} findings [out]
  ;; Return diagnostic coordinates and rule IDs only. Never forward process logs.
  (mapv #(subvec % 1) (re-seq #"(?m)^([0-9]+)\.clj:([0-9]+):([0-9]+): (SL[0-9]+)\b" out)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} inspect! [classpath request]
  (let [[fix? contents] request]
    (check! (and (vector? request) (= 2 (count request)) (boolean? fix?)
                 (vector? contents) (<= 1 (count contents) 64) (every? string? contents)))
    (fs/with-temp-dir [root {:prefix "stratum-"}]
      (let [names (mapv #(str % ".clj") (range (count contents)))
            files (mapv #(str (fs/path root %)) names)
            _ (run! (fn [[f body]] (spit f body :encoding "UTF-8")) (map vector files contents))
            {:keys [exit out]} (apply execute! {:dir root :env {"HOME" (str root)} :out :string :err :string}
                                      (str (fs/which "bb")) "-cp" classpath "-m" "stratum-lint.interface"
                                      (if fix? (cons "--fix" names) names))]
        (check! (#{0 1} exit))
        [exit (findings out) (when fix? (mapv #(slurp % :encoding "UTF-8") files))]))))

(defn ^{:stratum 1} connect! [path request]
  (with-open [socket (SocketChannel/open (UnixDomainSocketAddress/of (str path)))]
    (send! socket request)
    (receive! socket)))

(defn ^{:stratum 1} run-client! [exchange [flag deps main entry & args]]
  (check! (and (= ["-Sdeps" "-m" "stratum-lint.interface"] [flag main entry])
               (= {:deps {'io.github.miniforge-ai/stratum-lint {:git/sha pin :deps/root "clojure"}}}
                  (edn/read-string deps))))
  (let [fix? (= "--fix" (first args))
        files (if fix? (next args) args)]
    (check! (seq files))
    ;; A finding in an early batch must survive later passes. A transport
    ;; error in any batch aborts the command, including in warning mode.
    (reduce
      (fn [result batch]
        (let [paths (vec batch)
              contents (mapv #(slurp (fs/file %) :encoding "UTF-8") paths)
              [exit issues fixed :as response] (exchange [fix? contents])]
          ;; The hook can be configured to tolerate findings. Reserve status 1
          ;; strictly for a well-formed response with an actual lint finding.
          (check! (and (vector? response) (= 3 (count response)) (vector? issues)
                       (if (empty? issues) (= 0 exit) (= 1 exit))
                       (if fix? (and (vector? fixed) (= (count fixed) (count paths)) (every? string? fixed))
                           (nil? fixed))))
          (doseq [[idx line col rule] issues]
            (check! (and (every? #(re-matches #"[0-9]+" %) [idx line col]) (re-matches #"SL[0-9]+" rule)))
            (println (str (nth paths (parse-long idx)) ":" line ":" col ": " rule)))
          (when fix?
            (doseq [[file before after] (map vector paths contents fixed) :when (not= before after)]
              (check! (= before (slurp (fs/file file) :encoding "UTF-8")))
              (spit (fs/file file) after :encoding "UTF-8")))
          (max result exit)))
      0 (partition-all 64 files))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} serve! [path classpath run]
  (with-open [listener (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
    (.bind listener (UnixDomainSocketAddress/of (str path)))
    (with-thread!
      (fn []
        (while (.isOpen listener)
          (with-open [socket (.accept listener)]
            (with-thread! #(send! socket (inspect! classpath (receive! socket)))
                          (fn [^Thread thread] (.join thread (long deadline-ms)))))))
      (fn [_] (run)))))

(defn ^{:stratum 2} -main [& args]
  (System/exit (client-status #(run-client! (partial connect! "/bridge/ipc/lint.sock") args))))
