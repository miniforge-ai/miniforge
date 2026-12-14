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
(ns ai.miniforge.etl.qualification.preflight-pipelines
  "Builds what a preflight gate fixture describes: the pipeline and context
   the pipeline runner executes, with fixed ids, and the pipeline EDN and
   file env the ETL entry point loads. Every pipeline is ingest → middle →
   publish."
  (:require
   [ai.miniforge.data-quality.interface :as dq]
   [ai.miniforge.etl.qualification.preflight-fixtures :as fx])
  (:import
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} keep-records [records _config] records)

(defn- ^{:stratum 0} spawn-fixture-child
  "A spawn fn returning the fixture's :fixture/spawn child."
  [fixture]
  (fn [_records _config] [(:fixture/spawn fixture)]))

(defn- ^{:stratum 0} broken-rule-stage
  "A validate stage whose one rule runs the check `rule` names."
  [rule]
  (let [check    (get fx/rule-checks rule)
        rule-def (dq/custom-rule :fixture-rule check)]
    {:stage/family :validate
     :stage/config {:stage/quality-pack {:pack/id    :fixture-pack
                                         :pack/rules [rule-def]}}}))

(defn- ^{:stratum 0} fixture-middle
  "The fixture's :fixture/middle over a declared pass-through."
  [fixture]
  (merge {:stage/family :normalize
          :stage/config {:stage/pass-through? true}}
         (:fixture/middle fixture)))

(defn ^{:stratum 0} pack-env
  "File connectors reading `input` and writing `output`."
  [input output]
  (let [{:keys [ingest publish]} fx/stage-names]
    {:env/name       "preflight-gate"
     :env/connectors {:conn/in  {:connector/type :file}
                      :conn/out {:connector/type :file}}
     :env/stages     {ingest  {:file/path input :file/format :edn}
                      publish {:file/path output :file/format :edn}}}))

(defn- ^{:stratum 0} pack-ingest [fixture]
  {:stage/name            (:ingest fx/stage-names)
   :stage/family          :ingest
   :stage/connector-ref   :conn/in
   :stage/input-datasets  []
   :stage/output-datasets [:ds/raw]
   :stage/dependencies    []
   :stage/config          (get fixture :fixture/ingest {})})

(def ^{:stratum 0} ^:private pack-publish
  {:stage/name            (:publish fx/stage-names)
   :stage/family          :publish
   :stage/connector-ref   :conn/out
   :stage/input-datasets  [:ds/mid]
   :stage/output-datasets []
   :stage/dependencies    [(:middle fx/stage-names)]})

(defn- ^{:stratum 0} runner-ingest [fixture]
  {:stage/id              (:ingest fx/ids)
   :stage/name            (:ingest fx/stage-names)
   :stage/family          :ingest
   :stage/connector-ref   (:source fx/ids)
   :stage/input-datasets  []
   :stage/output-datasets [(:raw fx/ids)]
   :stage/dependencies    []
   :stage/config          (get fixture :fixture/ingest {})})

(def ^{:stratum 0} ^:private runner-publish
  {:stage/id              (:publish fx/ids)
   :stage/name            (:publish fx/stage-names)
   :stage/family          :publish
   :stage/connector-ref   (:sink fx/ids)
   :stage/input-datasets  [(:mid fx/ids)]
   :stage/output-datasets []
   :stage/dependencies    [(:middle fx/ids)]})

;; Middle stages, around the processing a fixture gives them
(defn- ^{:stratum 0} pack-middle [processing]
  (merge {:stage/name            (:middle fx/stage-names)
          :stage/input-datasets  [:ds/raw]
          :stage/output-datasets [:ds/mid]
          :stage/dependencies    [(:ingest fx/stage-names)]}
         processing))

(defn- ^{:stratum 0} runner-middle [processing]
  (merge {:stage/id              (:middle fx/ids)
          :stage/name            (:middle fx/stage-names)
          :stage/input-datasets  [(:raw fx/ids)]
          :stage/output-datasets [(:mid fx/ids)]
          :stage/dependencies    [(:ingest fx/ids)]}
         processing))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} runner-processing
  "A validate stage with a broken rule, or the fixture's :fixture/middle
   over a declared pass-through."
  [fixture]
  (if-let [rule (:fixture/rule fixture)]
    (broken-rule-stage rule)
    (fixture-middle fixture)))

(defn ^{:stratum 1} runner-context
  "The registered transform and spawn fn; every other name is unresolved."
  [fixture]
  (let [spawn (spawn-fixture-child fixture)]
    {:transforms {:registered-transform keep-records}
     :spawn-fns  {:registered-spawn spawn}}))

(defn ^{:stratum 1} pack-pipeline
  "The pipeline EDN the ETL entry point loads for `fixture`."
  [fixture]
  (let [middle (pack-middle (fixture-middle fixture))
        stages [(pack-ingest fixture) middle pack-publish]]
    {:pipeline/name            "Preflight Gate"
     :pipeline/version         "1.0.0"
     :pipeline/mode            :full-refresh
     :pipeline/input-datasets  []
     :pipeline/output-datasets []
     :pipeline/stages          stages}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} runner-pipeline
  "The pipeline the runner executes for `fixture`, with any fields the
   fixture declares under :fixture/declared."
  [fixture]
  (let [middle (runner-middle (runner-processing fixture))
        stages [(runner-ingest fixture) middle runner-publish]]
    (merge {:pipeline/id              #uuid "00000000-0000-4000-8000-000000000000"
            :pipeline/name            "Preflight Gate"
            :pipeline/version         "1.0.0"
            :pipeline/mode            :full-refresh
            :pipeline/input-datasets  []
            :pipeline/output-datasets []
            :pipeline/created-at      Instant/EPOCH
            :pipeline/updated-at      Instant/EPOCH
            :pipeline/stages          stages}
           (:fixture/declared fixture))))

(comment
  (runner-pipeline (fx/by-id :rule-throws))
  (pack-pipeline (first fx/named-faults)))
