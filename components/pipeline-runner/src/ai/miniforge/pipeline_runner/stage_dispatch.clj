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
(ns ai.miniforge.pipeline-runner.stage-dispatch
  "Run a stage with the executor for its family, on records the pipeline's
   :pipeline/record-id can name."
  (:require
   [ai.miniforge.pipeline-runner.connector-stage :refer [execute-ingest-stage execute-publish-stage]]
   [ai.miniforge.pipeline-runner.processing-stage :refer [execute-transform-stage execute-validate-stage]]
   [ai.miniforge.pipeline-runner.record-identity :as record-identity]
   [ai.miniforge.pipeline-runner.stage-result :refer [stage-result]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private per-record-families
  "Families whose stages answer for each record they are given, by id."
  #{:validate :publish})

(defn- ^{:stratum 0} dispatch
  "Call the executor for the stage's :stage/family."
  [stage-def connectors context {:keys [datasets records]}]
  (case (:stage/family stage-def)
    :ingest   (execute-ingest-stage stage-def connectors context)
    :publish  (execute-publish-stage stage-def
                                     connectors
                                     (assoc context :publish/datasets datasets)
                                     records)
    :validate (execute-validate-stage stage-def context records)
    (execute-transform-stage stage-def context records)))

(defn- ^{:stratum 0} with-read-ids
  "`failure`, of a stage that produced some of `records` without an id, with
   the ids of the others under :stage/read-ids. The records go, and the run
   still says what became of each one it can name."
  [failure record-id records]
  (assoc failure :stage/read-ids (filterv some? (record-identity/record-ids record-id records))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-stage
  "Run the stage on `inputs`. It fails when a record cannot be named by the
   record id the pipeline declares: one it was given, for a validate or
   publish stage, before its rules or its sink see any; or one it produced."
  [{:stage/keys [id name family] :as stage-def} connectors context inputs]
  (let [record-id   (:pipeline/record-id context)
        per-record? (contains? per-record-families family)
        given       (when per-record? (record-identity/problem record-id name (:records inputs) true))]
    (if given
      (stage-result id name :failed given)
      (let [result   (dispatch stage-def connectors context inputs)
            produced (record-identity/problem record-id name (:records result) false)]
        (if produced
          (stage-result id name :failed (with-read-ids produced record-id (:records result)))
          result)))))

(comment
  (run-stage {:stage/id (random-uuid) :stage/name "N" :stage/family :normalize
              :stage/config {:stage/pass-through? true}}
             {} {:pipeline/record-id :id} {:datasets {} :records [{:id 1}]}))
