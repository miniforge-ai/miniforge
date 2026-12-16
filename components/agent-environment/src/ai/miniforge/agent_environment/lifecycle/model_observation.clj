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
(ns ai.miniforge.agent-environment.lifecycle.model-observation
  "Deadline-bound observation for hosted model readiness."
  (:require
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.refusal :as refusal])
  (:import [java.time Duration Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-observe-ms 5000)

(defn- ^{:stratum 0} observe-within [provider target timeout-ms]
  ;; The observer is read-only. If its subprocess cleanup continues after
  ;; the deadline, it cannot retain the caller's grant admission locks.
  (let [read! (future (protocol/observe-model-target provider target timeout-ms))]
    (try
      (let [seen (deref read! timeout-ms ::timed-out)]
        (if (= ::timed-out seen)
          (refusal/reason-anomaly :anomalies.agent-environment/observe-timeout {:timeout-ms timeout-ms})
          seen))
      (catch InterruptedException _
        (.interrupt (Thread/currentThread))
        (refusal/reason-anomaly :anomalies.agent-environment/observe-interrupted {}))
      (finally (future-cancel read!)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} observe [provider target ^Instant now ^Instant deadline]
  (let [timeout-ms (min max-observe-ms (.toMillis (Duration/between now deadline)))]
    (cond
      (not (pos? timeout-ms))
      (refusal/reason-anomaly :anomalies.agent-environment/observe-timeout {:timeout-ms 0})
      (not (satisfies? protocol/ModelObservationProvider provider))
      (refusal/reason-anomaly :anomalies.agent-environment/readiness-unsupported {})
      :else (observe-within provider target timeout-ms))))

(comment ::hosted-model-readiness)
