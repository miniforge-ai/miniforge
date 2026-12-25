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
(ns ai.miniforge.gate.git-change-config
  "The deadline of a gate's commands that read the change, and the bound
   on the cleanup commands after them, read from
   config/gate/git-change.edn and checked against `GitChangeConfig` when
   this namespace loads."
  (:require
   [ai.miniforge.config.interface :as config]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-timeout-ms
  "Deadline used when config/gate/git-change.edn leaves
   :gate/git-timeout-ms out: 60 s, the value that file ships with."
  (* 60 1000))

(def ^{:stratum 0} default-cleanup-timeout-ms
  "Bound used when config/gate/git-change.edn leaves
   :gate/cleanup-timeout-ms out: 60 s, the value that file ships with."
  (* 60 1000))

(def ^{:stratum 0} config-path
  "Classpath resource holding the deadline and the cleanup bound."
  "config/gate/git-change.edn")

(def ^{:stratum 0} GitChangeConfig
  "The deadline and the cleanup bound, each a positive whole number of
   milliseconds, at most Integer/MAX_VALUE (about 24 days), so that it
   stays a long in nanoseconds."
  [:map
   [:gate/git-timeout-ms [:int {:min 1 :max Integer/MAX_VALUE}]]
   [:gate/cleanup-timeout-ms [:int {:min 1 :max Integer/MAX_VALUE}]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured-ms
  "The milliseconds `config`, a parsed git-change.edn, sets for K, or K's
   fallback (`default-timeout-ms` or `default-cleanup-timeout-ms`) when it
   leaves K out. Throws when a value fails `GitChangeConfig`, so a bad
   bound stops startup instead of reaching a gate."
  [config k]
  (let [fallbacks {:gate/git-timeout-ms     default-timeout-ms
                   :gate/cleanup-timeout-ms default-cleanup-timeout-ms}]
    (get (m/coerce GitChangeConfig (merge fallbacks config)) k)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} timeout-ms
  "Deadline for one `git-change/run` call, from `config-path`. A missing
   or malformed file throws, as `config/load-config-resource` does."
  (configured-ms (config/load-config-resource config-path) :gate/git-timeout-ms))

(def ^{:stratum 2} cleanup-timeout-ms
  "Bound on one `git-change/cleanup!` call, from `config-path`, read as
   `timeout-ms` is."
  (configured-ms (config/load-config-resource config-path) :gate/cleanup-timeout-ms))

;------------------------------------------------------------------------------ Rich Comment
(comment
  timeout-ms
  (configured-ms {} :gate/git-timeout-ms)
  :leave-this-here)
