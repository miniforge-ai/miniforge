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
(ns ai.miniforge.etl.qualification.preflight
  "Gate scenario for strict pipeline preflight (issue 2422). Runs every
   fixture through the pipeline runner and the ETL entry point, validates
   the shipped packs, reads the user guide, and reports one result per
   acceptance criterion. `bb qualify pipeline/preflight` runs `-main`."
  (:require
   [ai.miniforge.etl.qualification.messages :as msg]
   [ai.miniforge.etl.qualification.preflight-criteria :as criteria]
   [ai.miniforge.etl.qualification.preflight-fixtures :as fx]
   [ai.miniforge.etl.qualification.preflight-runs :as runs]
   [ai.miniforge.qualification.interface :as qualification]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} gate
  {:gate/id       :pipeline/preflight
   :gate/title    (msg/t :gate/preflight-title)
   :gate/issue    2422
   :gate/criteria [{:criterion/id          :preflight/before-io
                    :criterion/description (msg/t :criterion/before-io)}
                   {:criterion/id          :preflight/structured-refusal
                    :criterion/description (msg/t :criterion/structured-refusal)}
                   {:criterion/id          :preflight/explicit-pass-through
                    :criterion/description (msg/t :criterion/explicit-pass-through)}
                   {:criterion/id          :preflight/rule-execution-error
                    :criterion/description (msg/t :criterion/rule-execution-error)}
                   {:criterion/id          :preflight/shipped-packs
                    :criterion/description (msg/t :criterion/shipped-packs)}
                   {:criterion/id          :preflight/stage-docs
                    :criterion/description (msg/t :criterion/stage-docs)}]})

(defn ^{:stratum 0} observe
  "Run every fixture and read everything the criteria judge, relative to
   the workspace at `root`."
  [root]
  {:runner         (into {} (map (juxt :fixture/id runs/run-in-runner)) fx/runner-fixtures)
   :etl            (runs/with-temp-dir
                     (fn [dir]
                       (into {} (map (juxt :fixture/id #(runs/run-through-etl dir %))) fx/etl-fixtures)))
   :packs          (mapv #(runs/validate-shipped root %) fx/shipped-packs)
   :unlisted-packs (runs/unlisted-packs root)
   :docs           (runs/read-docs root)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} scenario
  "The gate's ScenarioOutput for the workspace at `root`."
  [root]
  (let [observed (observe root)]
    {:scenario/fixtures fx/fixtures
     :scenario/config   (runs/config root)
     :scenario/results  (mapv #(% observed)
                              [criteria/before-io
                               criteria/structured-refusal
                               criteria/explicit-pass-through
                               criteria/rule-execution-error
                               criteria/shipped-packs
                               criteria/stage-docs])}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main
  "Run the gate on the workspace in the current directory, print its
   summary, and exit with its exit code. The arguments are the command that
   repeats the run."
  [& command]
  (let [result (qualification/run-gate! gate (partial scenario ".") {:command (vec command)})]
    (run! println (qualification/summary-lines result))
    (shutdown-agents)
    (System/exit (qualification/exit-code result))))
