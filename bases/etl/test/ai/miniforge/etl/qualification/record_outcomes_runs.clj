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
   [ai.miniforge.etl.qualification.record-outcomes-pipelines :as pipelines]
   [ai.miniforge.etl.qualification.record-outcomes-service :as service]
   [ai.miniforge.etl.report :as report]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.schema.interface :as schema]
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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-fixture
  "`runs` with what running `fixture` gave, under its id: the :result of
   `run-pack`, the :requests the run made of the service and, under :taken,
   how often the service has taken each record by then. A fixture that
   recovers goes on from the run in `runs` that it names."
  [{:keys [service input pipeline-file env-file]} runs {:fixture/keys [id recovers] :as fixture}]
  (let [{:keys [pipeline env]} (pipelines/pack fixture input)
        before        (count (:requests @service))
        earlier       (get-in runs [recovers :result :pipeline-run :pipeline-run/id])
        context       (if recovers {:outcomes/recover earlier} {})
        pipeline-path (write-edn! pipeline-file pipeline)
        env-path      (write-edn! env-file env)
        result        (service/with-service service fixture #(runner/run-pack pipeline-path env-path context))
        {:keys [requests taken]} @service]
    (assoc runs id {:result result :requests (subvec requests before) :taken taken})))

(defn- ^{:stratum 1} observed
  "What a run's result and the file it left say, as plain data, with the
   run's :requests and what the service has :taken."
  [{:keys [result requests taken]}]
  (let [{:keys [pipeline-run]} result
        path     (:outcomes/path result)
        problems (mapv :preflight/problem (:preflight/problems result))
        stages   (mapv stage-summary (:pipeline-run/stage-runs pipeline-run))
        file     (when path (edn/read-string (slurp path)))]
    {:success?   (schema/succeeded? result)
     :status     (:pipeline-run/status pipeline-run)
     :run-id     (:pipeline-run/id pipeline-run)
     :exit-code  (report/exit-code result)
     :problems   problems
     :stage-runs stages
     :file       file
     :requests   requests
     :taken      taken}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-in-order
  "Run `fixtures` one after the other against one service, as one pipeline
   file under `dir`. Returns {fixture-id run}, where a run also has the
   :requests it made and, under :taken, how often the service has taken each
   record by then."
  [dir fixtures]
  (let [input         (write-edn! (io/file dir pipelines/input-name) fx/records)
        pipeline-file (io/file dir "pipeline.edn")
        env-file      (io/file dir "env.edn")
        files         {:service (service/new-service) :input input :pipeline-file pipeline-file :env-file env-file}]
    (update-vals (reduce (partial run-fixture files) {} fixtures) observed)))

(comment
  (run-in-order "/tmp/record-outcomes-gate" (take 1 fx/deliveries)))
