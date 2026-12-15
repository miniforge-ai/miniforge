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
(ns ai.miniforge.etl.qualification.admitted-plan-worker
  "The admitted-plan gate's fresh process. It reads a plan's JSON, decodes
   it, runs it on a local backend with the gate's stage registry, and
   writes a report. `admitted-plan-runs/run-in-fresh-jvm` starts it."
  (:require
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]
   [ai.miniforge.etl.qualification.admitted-plan-runs :as runs]
   [ai.miniforge.pipeline-plan.interface :as plan]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} report
  "Decode the plan in `json`, admit the gate's request again in this
   process, and run the decoded plan, publishing in `dir`."
  [json dir]
  (let [decoded (plan/decode json)]
    {:pid        (.pid (java.lang.ProcessHandle/current))
     :decoded    decoded
     :readmitted (plan/admit fx/request nil)
     :backend    (runs/run-through-backend decoded dir)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} -main
  "Write the report for the plan in `plan-path` to `report-path` as EDN."
  [plan-path dir report-path]
  (spit report-path (pr-str (report (slurp plan-path) dir)))
  (shutdown-agents)
  (System/exit 0))

(comment
  (report (plan/encode (plan/admit fx/request nil)) "target"))
