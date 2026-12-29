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
(ns ai.miniforge.subprocess.group-fixtures
  "Real children for the stop-group! tests: start them, read the pids
   they print, and clean them up. The component's group tests and the
   project's slower group integration tests share these. No pid here is
   written by hand; each comes from a child the test started."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   (java.io BufferedReader InputStreamReader)
   (java.lang ProcessHandle)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} grace-ms
  "Grace for each stop phase. sleep exits on its first SIGTERM."
  2000)

(def ^{:stratum 0} outliving-s
  "Seconds a child would run if no test stopped it: far longer than any test."
  600)

(defn ^{:stratum 0} on-path?
  [program]
  (some #(.canExecute (io/file % program))
        (str/split (str (System/getenv "PATH")) #":")))

(defn ^{:stratum 0} start!
  ^Process [argv]
  (.start (ProcessBuilder. ^java.util.List argv)))

(defn ^{:stratum 0} printed-pids
  "The first `n` lines `process` prints, as pids."
  [^Process process n]
  (mapv parse-long (take n (line-seq (BufferedReader. (InputStreamReader. (.getInputStream process)))))))

(defn ^{:stratum 0} handles
  [pids]
  (into [] (keep #(.orElse (ProcessHandle/of %) nil)) pids))

(defn ^{:stratum 0} exit!
  "Close `process`'s stdin and wait for it to exit; its exit code."
  [^Process process]
  (.close (.getOutputStream process))
  (.waitFor process))

(defn ^{:stratum 0} clean-up!
  "Test cleanup: the test's own children that are still running."
  [handles]
  (run! #(.destroyForcibly ^ProcessHandle %) (filter #(.isAlive ^ProcessHandle %) handles)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} session-launcher
  "A command prefix that runs its argument as the leader of a session of
   its own, keeping its pid, or nil: setsid on Linux, perl's POSIX
   setsid elsewhere, as the llm client's agent processes do."
  []
  (cond
    (on-path? "setsid") ["setsid"]
    (on-path? "perl")   ["perl" "-MPOSIX=setsid" "-e"
                         "setsid; exec {$ARGV[0]} @ARGV or die \"$ARGV[0]: $!\\n\""]))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (session-launcher)
  (on-path? "setsid")
  :leave-this-here)
