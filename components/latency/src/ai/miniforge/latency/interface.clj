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
(ns ai.miniforge.latency.interface
  "Latency in powers of ten, named for what a person waiting feels:
   `:latency/instant` under 100 ms, `:latency/flow` under 1 s,
   `:latency/attention` under 10 s, `:latency/waiting` under 100 s, and
   `:latency/away` beyond. The edges are config, `config/latency/buckets.edn`."
  (:require
   [ai.miniforge.latency.config :as config]
   [ai.miniforge.latency.core :as core]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} bucket
  "The bucket `ms` falls in, such as `:latency/flow` for 250."
  [ms]
  (core/bucket-in @config/shipped ms))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (bucket 250)
  :rcf)
