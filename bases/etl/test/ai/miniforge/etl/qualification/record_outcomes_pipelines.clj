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
(ns ai.miniforge.etl.qualification.record-outcomes-pipelines
  "The pipeline and the environment that each fixture of the record
   outcomes gate declares: Ingest → Check → Publish, from a local file to
   the gate's fake service."
  (:require
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} input-name
  "The file a run reads its records from, in the directory of its runs."
  "input.edn")

(defn- ^{:stratum 0} quality-pack
  "A pack with the custom rule `rule`, or one that requires a :value."
  [rule]
  {:pack/id    :gate-pack
   :pack/rules [(if rule
                  {:rule/type :custom :rule/id rule}
                  {:rule/type :required :rule/field :value})]})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pack
  "{:pipeline :env} as `fixture` declares them, reading `input`."
  [{:fixture/keys [publication rule repeatable?]} input]
  (let [{:keys [ingest check publish]} fx/stage-names
        stages [{:stage/name            ingest
                 :stage/family          :ingest
                 :stage/connector-ref   :conn/in
                 :stage/input-datasets  []
                 :stage/output-datasets [:ds/raw]
                 :stage/dependencies    []}
                {:stage/name            check
                 :stage/family          :validate
                 :stage/input-datasets  [:ds/raw]
                 :stage/output-datasets [:ds/checked]
                 :stage/dependencies    [ingest]
                 :stage/config          {:stage/quality-pack (quality-pack rule)}}
                {:stage/name            publish
                 :stage/family          :publish
                 :stage/connector-ref   :conn/out
                 :stage/input-datasets  [:ds/checked]
                 :stage/output-datasets []
                 :stage/dependencies    [check]}]]
    {:pipeline {:pipeline/name            "Record Outcomes Gate"
                :pipeline/version         "1.0.0"
                :pipeline/mode            :full-refresh
                :pipeline/record-id       :id
                :pipeline/publication     publication
                :pipeline/input-datasets  []
                :pipeline/output-datasets []
                :pipeline/stages          stages}
     :env      {:env/name       "record-outcomes-gate"
                :env/connectors {:conn/in  {:connector/type :file}
                                 :conn/out {:connector/type :gate-service}}
                :env/stages     {ingest  {:file/path input :file/format :edn}
                                 publish {:publish/repeatable? (true? repeatable?)}}}}))

(comment
  (pack (first fx/deliveries) input-name))
