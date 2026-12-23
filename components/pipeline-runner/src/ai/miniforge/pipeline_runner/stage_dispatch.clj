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
   [ai.miniforge.pipeline-runner.publication :as publication]
   [ai.miniforge.pipeline-runner.record-identity :as record-identity]
   [ai.miniforge.pipeline-runner.stage-result :refer [stage-result]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} dispatch
  "Call the executor for the stage's :stage/family."
  [stage-def connectors context {:keys [datasets records] :quality/keys [rejections]}]
  (case (:stage/family stage-def)
    :ingest   (execute-ingest-stage stage-def connectors context)
    :publish  (execute-publish-stage stage-def
                                     connectors
                                     (assoc context
                                            :publish/datasets datasets
                                            :quality/rejections rejections)
                                     records)
    :validate (execute-validate-stage stage-def context records)
    (execute-transform-stage stage-def context records)))

(defn- ^{:stratum 0} refused-before-start
  "The failure of a stage that may not see the records it was given: a
   validate or publish stage whose records the pipeline's record id cannot
   tell apart, or a publish stage whose publication policy forbids leaving
   out the records a rule rejected before it. Nil when it may start."
  [{:stage/keys [name family]} context {:keys [records] :quality/keys [rejections]}]
  (let [record-id (:pipeline/record-id context)
        policy    (publication/policy context)]
    (or (when (contains? #{:validate :publish} family)
          (record-identity/problem record-id name records true))
        (when (= :publish family)
          (publication/refusal policy name rejections)))))

(defn- ^{:stratum 0} with-read-ids
  "`failure`, of a stage that produced some of `records` without an id, with
   the ids of the others under :stage/read-ids. The records go, and the run
   still says what became of each one it can name."
  [failure record-id records]
  (assoc failure :stage/read-ids (filterv some? (record-identity/record-ids record-id records))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-stage
  "Run the stage on `inputs`. A stage that may not start fails before its
   rules or its sink see any record, and one that produces a record without
   the id the pipeline declares fails after it ran."
  [{:stage/keys [id name] :as stage-def} connectors context inputs]
  (if-let [refused (refused-before-start stage-def context inputs)]
    (stage-result id name :failed refused)
    (let [record-id (:pipeline/record-id context)
          result    (dispatch stage-def connectors context inputs)
          unnamed   (record-identity/problem record-id name (:records result) false)]
      (if unnamed
        (stage-result id name :failed (with-read-ids unnamed record-id (:records result)))
        result))))

(comment
  (run-stage {:stage/id (random-uuid) :stage/name "N" :stage/family :normalize
              :stage/config {:stage/pass-through? true}}
             {} {:pipeline/record-id :id} {:datasets {} :records [{:id 1}]}))
