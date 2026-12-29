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
(ns ai.miniforge.pipeline-runner.scheduler
  "One scheduling step: run the next ready stage with its collected inputs,
   and take its result into the run's progress, once its journal has it."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.pipeline-runner.journal :as journal]
            [ai.miniforge.pipeline-runner.progress :as progress]
            [ai.miniforge.pipeline-runner.stage-exec :refer [execute-stage]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-attempt!
  "Run stage `stage-id`, whose journal has `attempt` as started, and return
   `progress` after it; see `progress/advance!`. With :halted, an anomaly,
   the journal could not say how the stage ended."
  [run-atom progress connectors context stage-id attempt]
  (let [stage-def (get-in progress [:stages stage-id])
        _         (progress/start-task! run-atom stage-id)
        inputs    (progress/inputs progress context stage-def)
        result    (execute-stage stage-def connectors (progress/naming-stages progress context) inputs)
        recorded  (journal/record! (:pipeline-run/owned context) attempt result)
        advanced  (progress/advance! run-atom progress stage-id (:result recorded))]
    (cond-> advanced
      (:anomaly recorded) (assoc :halted (:anomaly recorded)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} step!
  "Execute the next ready stage and return `progress` after it. With
   :halted, an anomaly, the run's journal could not say that the stage
   starts, so it did not, or how it ended. Nothing may run after that."
  [run-atom progress connectors context]
  (let [stage-id  (first (dag/ready-tasks @run-atom))
        stage-def (get-in progress [:stages stage-id])
        attempt   (journal/start! (:pipeline-run/owned context) connectors stage-def)]
    (if (anomaly/anomaly? attempt)
      (assoc progress :halted attempt)
      (run-attempt! run-atom progress connectors context stage-id attempt))))

(comment
  (dag/ready-tasks {:run/tasks {}}))
