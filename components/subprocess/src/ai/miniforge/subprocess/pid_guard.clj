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
(ns ai.miniforge.subprocess.pid-guard
  "Which pids a stop may signal: never init or launchd (pid 1), nor this
   JVM. `termination/signal-handles!` checks every handle against it."
  (:import
   (java.lang ProcessHandle)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} signalable?
  "True when `pid` may be signalled: a whole number above 1 that is not
   this JVM's pid."
  [pid]
  (and (int? pid) (< 1 pid) (not= pid (.pid (ProcessHandle/current)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (signalable? (.pid (ProcessHandle/current)))
  :leave-this-here)
