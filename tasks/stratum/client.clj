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
(ns stratum.client
  "Worker adapter. File paths and tool options stay in the caller."
  (:require [babashka.fs :as fs]
            [stratum.lifecycle :as lifecycle]
            [stratum.policy :as policy]
            [stratum.wire :as wire])
  (:import [java.net UnixDomainSocketAddress]
           [java.nio.channels SocketChannel]
           [java.nio.file Files]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} exchange! [path request]
  (with-open [socket (SocketChannel/open (UnixDomainSocketAddress/of (str path)))]
    (wire/send! socket :request request)
    (wire/receive! socket)))

(defn- ^{:stratum 0} check-source! [file expected]
  (wire/check! (= expected (Files/readString file)) :stratum/source-changed))

(defn- ^{:stratum 0} report! [paths [idx line col rule]]
  (let [path (nth paths (parse-long idx))
        location (str path ":" line ":" col ":")]
    (println location rule)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} batch! [fix? sources reply]
  (let [paths (mapv first sources)
        files (mapv fs/path paths)
        contents (mapv second sources)
        [exit issues fixed] (wire/response! fix? (count files) reply)]
    (run! (partial report! paths) issues)
    (doseq [[file before after] (map vector files contents fixed) :when (not= before after)]
      (check-source! file before)
      (spit (fs/file file) after :encoding wire/encoding))
    [exit (mapv vector files (or fixed contents))]))

(defn- ^{:stratum 1} verified-status [results]
  ;; A later batch can race an edit in an earlier one, even on a plain check.
  (doseq [[_ expected] results [file body] expected] (check-source! file body))
  (apply max (map first results)))

(defn ^{:stratum 1} connect! [path request]
  (let [reply (promise)
        timeout (:stratum/client-timeout-ms @policy/settings)]
    (lifecycle/within! timeout #(deliver reply (exchange! path request)))
    (wire/check! (realized? reply) :stratum/unavailable)
    @reply))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} status
  "Return the highest finding status across batches. Any transport failure is fatal."
  [exchange args]
  (try
    (let [fix? (= policy/fix-flag (first args))
          files (if fix? (next args) args)
          sources (map #(vector % (Files/readString (fs/path %))) files)
          batches (wire/batches fix? sources)]
      (letfn [(inspect! [group]
                (let [reply (exchange [fix? (mapv second group)])]
                  (if (and (= wire/split-reply reply) (next group))
                    (mapcat inspect! (split-at (quot (count group) 2) group))
                    [(batch! fix? group reply)])))]
        (verified-status (into [] (mapcat inspect!) batches))))
    (catch Exception _ policy/tool-error)))
