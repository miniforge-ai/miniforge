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
(ns ai.miniforge.gate.timeouts-config
  "The gates' deadlines, read from config/gate/timeouts.edn and checked
   against `Timeouts` when this namespace loads. Every key is required:
   the file is the only place a deadline is set."
  (:require
   [ai.miniforge.config.interface :as config]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-path
  "Classpath resource holding the gates' deadlines."
  "config/gate/timeouts.edn")

(def ^{:stratum 0} Timeouts
  "Every deadline is required, a positive whole number of milliseconds.
   The read and cleanup deadlines of `git-change/run` and
   `git-change/cleanup!` are at most Integer/MAX_VALUE (about 24 days):
   `subprocess/run-bounded` turns them into nanoseconds, which must stay a
   long."
  [:map
   [:gate/capsule-read-timeout-ms [:int {:min 1}]]
   [:gate/git-timeout-ms [:int {:min 1 :max Integer/MAX_VALUE}]]
   [:gate/cleanup-timeout-ms [:int {:min 1 :max Integer/MAX_VALUE}]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured-timeouts
  "TIMEOUTS, a parsed timeouts.edn, checked against `Timeouts`. Throws for
   a missing key or a bad value, so a bad deadline stops the gates loading
   instead of reaching a command."
  [timeouts]
  (m/coerce Timeouts timeouts))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} timeouts
  "The gates' deadlines, from `config-path`. A missing or malformed file
   throws, as `config/load-config-resource` does."
  (configured-timeouts (config/load-config-resource config-path)))
