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
(ns ai.miniforge.etl.qualification.preflight-observe
  "Runs every preflight gate fixture and gathers what the criteria judge."
  (:require
   [ai.miniforge.etl.qualification.files :as files]
   [ai.miniforge.etl.qualification.preflight-fixtures :as fx]
   [ai.miniforge.etl.qualification.preflight-runs :as runs]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} runner-runs []
  (into {} (map (juxt :fixture/id runs/run-in-runner)) fx/runner-fixtures))

(defn- ^{:stratum 0} etl-runs-in [dir]
  (into {} (map (juxt :fixture/id (partial runs/run-through-etl dir))) fx/etl-fixtures))

(defn- ^{:stratum 0} pack-validations [root]
  (mapv (partial runs/validate-shipped root) fx/shipped-packs))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} observe
  "{:runner {fixture-id run} :etl {fixture-id run} :packs [validation]
    :unlisted-packs [path] :docs text} for the workspace at `root`."
  [root]
  (let [runner (runner-runs)
        etl    (files/with-temp-dir etl-runs-in)
        packs  (pack-validations root)]
    {:runner         runner
     :etl            etl
     :packs          packs
     :unlisted-packs (runs/unlisted-packs root)
     :docs           (runs/read-docs root)}))

(comment
  (keys (:runner (observe "."))))
