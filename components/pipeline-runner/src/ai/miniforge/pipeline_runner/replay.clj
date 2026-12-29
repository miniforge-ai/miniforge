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
(ns ai.miniforge.pipeline-runner.replay
  "Going on with a run whose process died. Its progress is rebuilt from the
   results its journal holds, by the steps that a running stage's result
   goes through, so the run atom and every spawned stage are as they were."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.pipeline-run-store.interface :as run-store]
            [ai.miniforge.pipeline-runner.connector-stage :refer [interrupted-publish]]
            [ai.miniforge.pipeline-runner.progress :as progress]
            [ai.miniforge.pipeline-runner.stage-exec :refer [with-outcome]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unknown
  "The result of stage `stage-def`, whose journal has no result: it was
   publishing when its process died, and may not publish again."
  [progress connectors context stage-def]
  (let [records (:records (progress/inputs progress context stage-def))]
    (with-outcome (interrupted-publish stage-def connectors context records))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} replayed
  [run-atom connectors context progress [stage-id result]]
  (let [stage-def (get-in progress [:stages stage-id])
        ended     (or result (unknown progress connectors context stage-def))]
    (progress/start-task! run-atom stage-id)
    (progress/advance! run-atom progress stage-id ended)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} replay!
  "`progress`, of a run that has run nothing in this process, after every
   stage that ended in an earlier one. With :halted, an anomaly, a stored
   result could not be read, and nothing may run."
  [run-atom progress connectors {:pipeline-run/keys [owned] :as context}]
  (let [ended (if owned (run-store/ended-results owned) [])]
    (if (anomaly/anomaly? ended)
      (assoc progress :halted ended)
      (reduce (partial replayed run-atom connectors context) progress ended))))

(comment
  (replay! (atom {}) (progress/begin []) {} {}))
