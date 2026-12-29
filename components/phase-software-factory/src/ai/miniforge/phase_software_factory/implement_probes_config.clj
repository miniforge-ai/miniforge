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
(ns ai.miniforge.phase-software-factory.implement-probes-config
  "The deadlines for implement's git probes in a governed run's capsule
   and host worktree, read from config/phase/implement-probes.edn and
   checked against `Probes` when this namespace loads. Every key is
   required: the file is the only place the deadlines are set.
   `probe-timeout-ms` cuts one to the time the run has left."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.release-executor.interface :as release-executor]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-path
  "Classpath resource holding implement's probe deadlines."
  "config/phase/implement-probes.edn")

(def ^{:stratum 0} Probes
  "Every deadline is required, a positive whole number of milliseconds no
   larger than Integer/MAX_VALUE, so adding it to the current time cannot
   overflow."
  [:map
   [:implement/capsule-git-timeout-ms [:int {:min 1 :max Integer/MAX_VALUE}]]
   [:implement/host-git-timeout-ms [:int {:min 1 :max Integer/MAX_VALUE}]]])

(defn ^{:stratum 0} probe-timeout-ms
  "TIMEOUT-MS, a probe's deadline from `probes`, cut to the time left before
   DEADLINE-MS, the run's deadline (N11 §2.2), less
   `release-executor/drain-grace-ms`, which `run-bounded` can take after its
   timeout. TIMEOUT-MS when the run has no deadline; nil when no time is
   left, and the probe does not start."
  [timeout-ms deadline-ms]
  (if-let [left (some-> deadline-ms (- (clock/now-ms) release-executor/drain-grace-ms))]
    (when (pos? left) (min timeout-ms left))
    timeout-ms))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured-probes
  "PROBES, a parsed implement-probes.edn, checked against `Probes`. Throws
   for a missing key or a bad value, so a bad deadline stops the phase
   loading instead of reaching a probe."
  [probes]
  (m/coerce Probes probes))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} probes
  "Implement's probe deadlines, from `config-path`. A missing or malformed
   file throws, as `config/load-config-resource` does."
  (configured-probes (config/load-config-resource config-path)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (:implement/capsule-git-timeout-ms probes)
  :leave-this-here)
