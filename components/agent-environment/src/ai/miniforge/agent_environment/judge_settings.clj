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
(ns ai.miniforge.agent-environment.judge-settings
  "Bounds on the readiness judge: how long one call may wait for ready, how
   many snapshots it takes, and the pause between them. The shipped values
   are in `judge.edn`; a controller may override any of them."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/agent-environment/judge.edn")

(defn ^{:stratum 0} millis
  "`seconds` as milliseconds, at most `limit-ms`: clamped before it is multiplied, so it cannot overflow."
  [seconds limit-ms]
  (if (> seconds (quot limit-ms 1000)) limit-ms (* 1000 seconds)))

(def ^{:stratum 0} Settings
  [:map {:closed true}
   [:judge/max-timeout-seconds pos-int?]
   [:judge/max-attempts pos-int?]
   [:judge/retry-interval-seconds pos-int?]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} defaults
  (delay (:agent-environment/judge (edn/read-string (slurp (io/resource resource))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolved
  "The shipped settings with `overrides` over them."
  [overrides]
  (merge @defaults overrides))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (resolved {:judge/max-attempts 1})
  :rcf)
