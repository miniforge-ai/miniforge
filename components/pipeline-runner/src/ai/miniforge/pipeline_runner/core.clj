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
(ns ai.miniforge.pipeline-runner.core
  (:require [ai.miniforge.pipeline-runner.messages :as msg]
            [ai.miniforge.schema.interface :as schema])
  (:import [java.util UUID]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} run-statuses
  "N3 §2.4 pipeline run statuses. A :partial run completed and left some
   record out, as its pipeline's publication policy allows."
  #{:pending :executing :completed :partial :failed :cancelled})

(defn ^{:stratum 0} create-pipeline-run
  "Create a new PipelineRun per N3 §2.4."
  [{:pipeline-run/keys [pipeline-id version mode] :as opts}]
  (let [now (Instant/now)
        run (merge
             {:pipeline-run/id (UUID/randomUUID)
              :pipeline-run/pipeline-id pipeline-id
              :pipeline-run/version version
              :pipeline-run/mode (or mode :full-refresh)
              :pipeline-run/status :pending
              :pipeline-run/input-dataset-versions []
              :pipeline-run/output-dataset-versions []
              :pipeline-run/stage-runs []
              :pipeline-run/connector-cursors {}
              :pipeline-run/policy-evaluations []
              :pipeline-run/created-at now}
             (dissoc opts :pipeline-run/pipeline-id :pipeline-run/version :pipeline-run/mode))]
    (schema/success :pipeline-run run)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} validate-pipeline-run
  [{:pipeline-run/keys [id pipeline-id version mode status]}]
  (let [errors
        (cond-> []
          (nil? id) (conj (msg/t :run/id-required))
          (nil? pipeline-id) (conj (msg/t :run/pipeline-id-required))
          (nil? version) (conj (msg/t :run/version-required))
          (not (contains? #{:full-refresh :incremental :backfill :reprocess} mode))
          (conj (msg/t :run/mode-invalid))
          (not (contains? run-statuses status))
          (conj (msg/t :run/status-invalid)))]
    (if (empty? errors)
      (schema/valid)
      (schema/invalid-with-errors errors))))
