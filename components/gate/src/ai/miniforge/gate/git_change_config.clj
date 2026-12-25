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
  "The deadline of a gate's commands that read the change, read from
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

(def ^{:stratum 0} config-path
  "Classpath resource holding the deadline."
  "config/gate/git-change.edn")

(def ^{:stratum 0} GitChangeConfig
  "The deadline is a positive whole number of milliseconds, at most
   Integer/MAX_VALUE (about 24 days), so that it stays a long in
   nanoseconds."
  [:map [:gate/git-timeout-ms [:int {:min 1 :max Integer/MAX_VALUE}]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured-timeout-ms
  "The deadline `config`, a parsed git-change.edn, sets, or
   `default-timeout-ms` when it leaves the key out. Throws when the value
   fails `GitChangeConfig`, so a bad deadline stops startup instead of
   reaching a gate."
  [config]
  (let [checked (m/coerce GitChangeConfig
                          (merge {:gate/git-timeout-ms default-timeout-ms} config))]
    (get checked :gate/git-timeout-ms)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} timeout-ms
  "Deadline for one `git-change/run` call, from `config-path`. A missing
   or malformed file throws, as `config/load-config-resource` does."
  (configured-timeout-ms (config/load-config-resource config-path)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  timeout-ms
  (configured-timeout-ms {})
  :leave-this-here)
