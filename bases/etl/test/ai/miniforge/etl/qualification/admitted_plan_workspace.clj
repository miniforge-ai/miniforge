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
(ns ai.miniforge.etl.qualification.admitted-plan-workspace
  "What the admitted-plan gate observes about this workspace: which
   execution backend the ETL entry point runs a pack on, and where the
   Temporal SDK is named."
  (:require
   [ai.miniforge.etl.qualification.preflight-fixtures :as preflight]
   [ai.miniforge.etl.qualification.preflight-pipelines :as pipelines]
   [ai.miniforge.etl.runner :as runner]
   [clojure.java.io :as io])
  (:import
   (java.io File)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} generic-paths
  "The plan and stage interfaces, the bricks they are built on, and the
   entry points that run under Babashka. None may name the Temporal SDK."
  ["components/pipeline-plan/src"
   "components/pipeline-plan/deps.edn"
   "components/pipeline-runner/src"
   "components/pipeline-runner/deps.edn"
   "components/pipeline-config/src"
   "components/pipeline-config/deps.edn"
   "components/pipeline/src"
   "components/pipeline/deps.edn"
   "components/connector/src"
   "components/connector/deps.edn"
   "bases/etl/src"
   "bases/etl/deps.edn"
   "bases/cli/src"
   "bases/cli/deps.edn"
   "components/bb-etl-runner/src"
   "components/bb-etl-runner/deps.edn"
   "projects/bb-utils/deps.edn"
   "projects/miniforge/deps.edn"
   "tasks"
   "bb.edn"])

(def ^{:stratum 0} ^:private temporal-sdk #"(?i)io\.temporal|temporal-sdk")

(defn- ^{:stratum 0} source-file? [^File f]
  (and (.isFile f)
       (some? (re-find #"\.(clj|cljc|edn)$" (.getName f)))))

(defn- ^{:stratum 0} write-edn! [dir file-name value]
  (let [f (io/file dir file-name)]
    (spit f (pr-str value))
    (.getPath f)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-pack-on
  "Run a three-stage pack through `etl.runner/run-pack` in `dir`, naming
   `kind` as its execution backend."
  [dir kind]
  (let [fixture  (preflight/by-id :pass-through-validate)
        input    (write-edn! dir "input.edn" preflight/input-records)
        output   (io/file dir (str (name kind) "-output.edn"))
        env      (write-edn! dir "env.edn" (pipelines/pack-env input (.getPath output)))
        pipeline (write-edn! dir "pipeline.edn" (pipelines/pack-pipeline fixture))
        result   (runner/run-pack pipeline env {:execution/backend kind})]
    {:success?   (:success? result)
     :anomaly    (get-in result [:anomaly :anomaly/type])
     :scheduled? (some? (:pipeline-run result))
     :published? (.exists output)}))

(defn ^{:stratum 1} temporal-mentions
  "{path {:files how-many-were-read :naming-temporal [file ...]}} for each
   of `paths` under `root`. A path that is gone has 0 files."
  [root paths]
  (into {}
        (map (fn [path]
               (let [files  (filter source-file? (file-seq (io/file root path)))
                     naming (filter #(re-find temporal-sdk (slurp %)) files)]
                 [path {:files           (count files)
                        :naming-temporal (mapv #(.getName ^File %) naming)}])))
        paths))

(comment
  (temporal-mentions "." generic-paths))
