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
(ns ai.miniforge.pipeline-runner.stage-exec
  "The single-stage executor: run one bound stage on its inputs and say how
   it ended as a typed outcome, so a local scheduler or a durable activity
   can call it on its own."
  (:require [ai.miniforge.pipeline-runner.connector-stage
             :refer [execute-ingest-stage execute-publish-stage]]
            [ai.miniforge.pipeline-runner.messages :as msg]
            [ai.miniforge.pipeline-runner.processing-stage
             :refer [execute-transform-stage execute-validate-stage]]
            [ai.miniforge.pipeline-runner.spawn :refer [with-spawns]]
            [ai.miniforge.pipeline-runner.stage-result :refer [stage-result]]
            [ai.miniforge.pipeline.interface :as pipeline]
            [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-stage
  "Dispatch to the executor for the stage's :stage/family."
  [stage-def connectors context {:keys [datasets records]}]
  (case (:stage/family stage-def)
    :ingest   (execute-ingest-stage stage-def connectors context)
    :publish  (execute-publish-stage stage-def
                                     connectors
                                     (assoc context :publish/datasets datasets)
                                     records)
    :validate (execute-validate-stage stage-def records)
    (execute-transform-stage stage-def context records)))

(defn- ^{:stratum 0} cancelled?
  "True when the context's :cancelled? fn returns true: the stage must not
   start. A context without one never cancels."
  [context]
  (if-let [cancelled-fn (:cancelled? context)]
    (true? (cancelled-fn))
    false))

(defn- ^{:stratum 0} cancelled-result [{:stage/keys [id name]}]
  (let [message (msg/t :run/stage-cancelled {:name name})]
    (stage-result id name :cancelled {:error-message message})))

(defn- ^{:stratum 0} unknown-family-result [{:stage/keys [id name family]}]
  (let [message (msg/t :run/unknown-family {:name name :family family})]
    (stage-result id name :failed {:error-message message
                                   :error-kind    :configuration})))

(defn- ^{:stratum 0} outcome-kind
  "How a stage ended. A failure is transient only when its anomaly category
   says a retry may succeed and no record went to a sink; any other failure
   is permanent, so a stage with effects is not retried on a guess."
  [result]
  (let [retryable? (and (response/retryable? (:anomaly/category result))
                        (empty? (:publish/deliveries result)))]
    (case (:status result)
      :completed :succeeded
      :cancelled :cancelled
      (if retryable? :transient-failure :permanent-failure))))

(defn- ^{:stratum 0} rejected-count
  "Records the stage's quality pack filtered out because an error-severity
   rule rejected them. A warning violation keeps its record, so the report's
   :report/failed overcounts; the records kept are the measure."
  [result]
  (let [report (:quality-report result)
        kept   (count (:records result))]
    (if report (- (:report/total report) kept) 0)))

(defn- ^{:stratum 0} record-artifacts
  "A reference to the records a stage produced, by stage id and count."
  [result]
  (let [records (:records result)
        n       (count records)]
    (if (some? records)
      [{:artifact/kind     :records
        :artifact/stage-id (:stage/id result)
        :artifact/count    n}]
      [])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} attempt-stage
  "A cancelled stage does not start. A stage whose family is not a stage
   family fails as a configuration error before dispatch, so no transform or
   pass-through runs for it."
  [stage-def connectors context inputs]
  (let [known-family? (contains? pipeline/stage-families (:stage/family stage-def))]
    (cond
      (cancelled? context) (cancelled-result stage-def)
      (not known-family?)  (unknown-family-result stage-def)
      :else                (run-stage stage-def connectors context inputs))))

(defn- ^{:stratum 1} outcome
  "The typed outcome of a stage result. The number of records a domain rule
   rejected is kept under :stage.outcome/rejected; a rejection is a record's
   outcome, not a stage failure."
  [result rejected]
  (let [kind      (outcome-kind result)
        artifacts (record-artifacts result)]
    {:stage.outcome/kind      kind
     :stage.outcome/rejected  rejected
     :stage.outcome/artifacts artifacts}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-stage
  "Run one bound stage on `inputs`, {:datasets {stage-name records} :records
   [...]} from its dependencies, and return its stage result with
   :stage/outcome. When the context's :cancelled? fn returns true the stage
   does not start and no connector opens. A stage whose :stage/family is
   missing or not a stage family is a permanent configuration failure.

   A completed stage whose config names a :stage/spawn-fn returns the
   children it spawns as data, under :stage/spawns: stage defs whose ids
   derive from this stage's id and each child's name, so a spawn fn that
   names the same children again gets the same ids. A spawn fn that is
   missing, throws or returns a malformed answer fails the stage; the
   requests must be plain data, as a plan's stages are."
  [stage-def connectors context inputs]
  (let [ran    (attempt-stage stage-def connectors context inputs)
        result (with-spawns stage-def context ran)]
    ;; Counted before the spawn: one that fails takes the records away.
    (assoc result :stage/outcome (outcome result (rejected-count ran)))))

(comment
  (execute-stage {:stage/id (random-uuid) :stage/name "N" :stage/family :normalize
                  :stage/config {:stage/pass-through? true}}
                 {} {} {:datasets {} :records [{:id 1}]}))
