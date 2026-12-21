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
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio.channels Channels ServerSocketChannel SocketChannel]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pin "ccde3a1182a3c68e6579a10bcc18506db3a5e469")

(defn ^{:stratum 0} check! [ok]
  (when-not ok (throw (ex-info (str :catalog/invalid-lint-request) {}))))

(defn ^{:stratum 0} receive! [socket]
  (let [in (DataInputStream. (Channels/newInputStream socket))
        size (.readInt in)]
    (when-not (<= 1 size 4194304) (throw (ex-info (str :catalog/lint-size) {})))
    (let [data (byte-array size)]
      (.readFully in data)
      (json/parse-string-strict (String. data "UTF-8")))))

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
            {:keys [exit out]} (apply p/sh {:dir root :env {"HOME" (str root)}}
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
        paths (vec (if fix? (next args) args))
        contents (mapv #(slurp (fs/file %) :encoding "UTF-8") paths)
        [exit issues fixed] (exchange [fix? contents])]
    (check! (and (#{0 1} exit) (or (not fix?) (= (count fixed) (count paths)))))
    (doseq [[idx line col rule] issues]
      (println (str (nth paths (parse-long idx)) ":" line ":" col ": " rule)))
    (when fix?
      (doseq [[file before after] (map vector paths contents fixed) :when (not= before after)]
        (check! (= before (slurp (fs/file file) :encoding "UTF-8")))
        (spit (fs/file file) after :encoding "UTF-8")))
    exit))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} serve! [path classpath run]
  (with-open [listener (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
    (.bind listener (UnixDomainSocketAddress/of (str path)))
    (let [server (future
                   (while (.isOpen listener)
                     (with-open [socket (.accept listener)]
                       (let [reply (future (send! socket (inspect! classpath (receive! socket))))]
                         ;; Malformed, stalled and broken requests close without a success response.
                         (try (deref reply 30000 nil)
                              (catch Exception _ nil)
                              (finally (future-cancel reply)))))))]
      (try (run)
           (finally (future-cancel server))))))

(defn ^{:stratum 2} -main [& args]
  (System/exit (run-client! (partial connect! "/bridge/lint.sock") args)))
