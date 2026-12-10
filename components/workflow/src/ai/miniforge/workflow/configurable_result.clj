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
(ns ai.miniforge.workflow.configurable-result
  "The values a configurable workflow builds: phase results made from an
   agent loop's result, error entries, and metrics."
  (:require
   [ai.miniforge.workflow.agent-factory :as factory]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} zero-metrics
  "Canonical zeroed metrics for configurable workflow results.
   Aliases dag-orchestrator's zero-metrics so both layers can't
   drift on what an empty metrics map looks like."
  dag-orch/zero-metrics)

(defn ^{:stratum 0} phase-error
  [error-type message & [extra]]
  (cond-> {:type error-type
           :message message}
    extra (merge extra)))

(defn ^{:stratum 0} execution-error
  [error-type message & [extra]]
  (cond-> {:type error-type
           :message message}
    extra (merge extra)))

(defn ^{:stratum 0} configurable-success?
  [phase-result]
  (true? (:success? phase-result)))

(defn- ^{:stratum 0} phase-execution-failed-message
  [error-message]
  (messages/t :configurable/phase-execution-failed {:error error-message}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} merge-phase-metrics
  [exec-metrics phase-metrics]
  (context/merge-metrics exec-metrics (or phase-metrics zero-metrics)))

(defn ^{:stratum 1} loop-exception-result
  [exception]
  (let [message (phase-execution-failed-message (.getMessage exception))]
    {:success false
     :error message
     :metrics zero-metrics}))

(defn ^{:stratum 1} build-successful-phase-result
  [loop-result phase-config]
  (let [raw-artifact (:artifact loop-result)
        metrics (get loop-result :metrics zero-metrics)
        standard-artifact (factory/build-artifact-for-phase raw-artifact
                                                            phase-config
                                                            metrics)]
    {:success? true
     :artifacts [standard-artifact]
     :errors []
     :metrics metrics}))

(defn ^{:stratum 1} build-failed-phase-result
  [loop-result phase-config]
  (let [metrics (get loop-result :metrics zero-metrics)
        message (get loop-result :error
                     (messages/t :configurable/default-phase-error))]
    {:success? false
     :artifacts []
     :errors [(phase-error :phase-failed
                           message
                           {:phase (:phase/id phase-config)})]
     :metrics metrics}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (build-failed-phase-result {:error "boom"} {:phase/id :plan})
  :leave-this-here)
