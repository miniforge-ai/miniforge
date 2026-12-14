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
(ns ai.miniforge.llm.agent-process-fixtures
  "Stub agent CLIs and the helpers that start them, read what they print,
   wait for them to leave the registry, and clean them up. The llm
   component's agent-process exit tests and the miniforge project's slower
   agent-process exit integration tests share these."
  (:require
   [ai.miniforge.llm.protocols.impl.llm-client.process-registry :as registry])
  (:import
   [java.io BufferedReader InputStreamReader]
   [java.lang ProcessHandle]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} exit-wait-ms
  "Bound on waiting for a stub to exit or to leave the registry. A deadline,
   not a sleep: the full wait is only spent when the behaviour is broken."
  5000)

(def ^{:stratum 0} stub-cli-cmd
  "A stub agent CLI that runs until its stdin closes, then exits 0."
  ["cat"])

(defn ^{:stratum 0} builder
  ^ProcessBuilder [cmd]
  (ProcessBuilder. ^java.util.List cmd))

(defn ^{:stratum 0} output-lines
  [^Process process]
  (line-seq (BufferedReader. (InputStreamReader. (.getInputStream process)))))

(defn ^{:stratum 0} kill!
  "Test cleanup, so a failing run does not leave 10-minute sleeps behind."
  [handles]
  (run! #(.destroyForcibly ^ProcessHandle %) handles))

(defn ^{:stratum 0} live-handles
  [pids]
  (keep #(.orElse (ProcessHandle/of %) nil) pids))

(defn ^{:stratum 0} deliver-once-gone!
  [left reg process]
  (when-not (contains? (registry/processes reg) process)
    (deliver left true)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} deregistered?
  "True once `process` leaves `reg`, false when `exit-wait-ms` passes first."
  [reg process]
  (let [left (promise)
        check! #(deliver-once-gone! left reg process)]
    (add-watch reg left (fn [_ _ _ _] (check!)))
    (check!)
    (try
      (deref left exit-wait-ms false)
      (finally
        (remove-watch reg left)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Starts nothing: a builder, and handles for no pids.
  (builder stub-cli-cmd)
  (live-handles [])
  :leave-this-here)
