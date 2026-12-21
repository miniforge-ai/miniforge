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
(ns ai.miniforge.etl.qualification.record-outcomes-runs
  "Runs the record outcomes gate's fixtures through `etl.runner/run-pack`,
   from a local file to the gate's fake service, and returns what happened
   as plain data."
  (:require
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]
   [ai.miniforge.etl.qualification.record-outcomes-service :refer [with-service]]
   [ai.miniforge.etl.report :as report]
   [ai.miniforge.etl.runner :as runner]
   [clojure.edn :as edn]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} write-edn! [file value]
  (io/make-parents file)
  (spit file (pr-str value))
  (str file))

(defn- ^{:stratum 0} stage-summary
  "A stage run without its records' deliveries, which the file has."
  [{:keys [quality-report anomaly] :as stage-run}]
  (assoc (select-keys stage-run [:stage/name :status :error-kind])
         :rule-errors      (mapv :error/kind (:quality/rule-errors stage-run))
         :violations       (count (:report/violations quality-report))
         :receipt/problems (get-in anomaly [:anomaly/data :receipt/problems] [])))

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

(defn- ^{:stratum 1} observed
  "What `result` and the file its run left say, as plain data."
  [{:keys [pipeline-run] :as result}]
  (let [path (:outcomes/path result)]
    {:success?   (true? (:success? result))
     :status     (:pipeline-run/status pipeline-run)
     :run-id     (:pipeline-run/id pipeline-run)
     :exit-code  (report/exit-code result)
     :problems   (mapv :preflight/problem (:preflight/problems result))
     :stage-runs (mapv stage-summary (:pipeline-run/stage-runs pipeline-run))
     :file       (when path (edn/read-string (slurp path)))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-in-order
  "Run `fixtures` one after the other against one service, as one pipeline
   file under `dir`. Returns {fixture-id run}, where a run also has the
   :requests it made and, under :taken, how often the service has taken each
   record by then."
  [dir fixtures]
  (let [service       (atom {:requests [] :taken {}})
        input         (write-edn! (io/file dir "input.edn") fx/records)
        pipeline-file (io/file dir "pipeline.edn")
        env-file      (io/file dir "env.edn")]
    (reduce
     (fn [runs {:fixture/keys [id recovers] :as fixture}]
       (let [{:keys [pipeline env]} (pack fixture input)
             before  (count (:requests @service))
             context (if recovers {:outcomes/recover (get-in runs [recovers :run-id])} {})
             paths   [(write-edn! pipeline-file pipeline) (write-edn! env-file env)]
             result  (with-service service fixture #(apply runner/run-pack (conj paths context)))
             {:keys [requests taken]} @service]
         (assoc runs id (assoc (observed result) :requests (subvec requests before) :taken taken))))
     {}
     fixtures)))

(comment
  (pack (first fx/deliveries) "input.edn"))
