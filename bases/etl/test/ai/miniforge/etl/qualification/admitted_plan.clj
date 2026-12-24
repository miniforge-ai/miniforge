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
(ns ai.miniforge.etl.qualification.admitted-plan
  "Gate scenario for admitted plans and bounded stage execution (issue
   2435). Runs one plan through the local API, a recording backend and a
   fresh JVM, probes admission, single stages, spawning and refusals, and
   reports one result per acceptance criterion. `bb qualify
   pipeline/admitted-plan` runs `-main`."
  (:require
   [ai.miniforge.etl.qualification.admitted-plan-criteria :as criteria]
   [ai.miniforge.etl.qualification.admitted-plan-faults :as faults]
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]
   [ai.miniforge.etl.qualification.admitted-plan-probes :as probes]
   [ai.miniforge.etl.qualification.admitted-plan-runs :as runs]
   [ai.miniforge.etl.qualification.admitted-plan-workspace :as workspace]
   [ai.miniforge.etl.qualification.files :as files]
   [ai.miniforge.etl.qualification.messages :as msg]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.qualification.interface :as qualification]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} gate
  {:gate/id       :pipeline/admitted-plan
   :gate/title    (msg/t :gate/admitted-plan-title)
   :gate/issue    2435
   :gate/criteria [{:criterion/id          :admitted-plan/stable-admission
                    :criterion/description (msg/t :criterion/stable-admission)}
                   {:criterion/id          :admitted-plan/fresh-jvm
                    :criterion/description (msg/t :criterion/fresh-jvm)}
                   {:criterion/id          :admitted-plan/stage-outcomes
                    :criterion/description (msg/t :criterion/stage-outcomes)}
                   {:criterion/id          :admitted-plan/stable-children
                    :criterion/description (msg/t :criterion/stable-children)}
                   {:criterion/id          :admitted-plan/parity
                    :criterion/description (msg/t :criterion/parity)}
                   {:criterion/id          :admitted-plan/refused-before-effect
                    :criterion/description (msg/t :criterion/refused-before-effect)}
                   {:criterion/id          :admitted-plan/temporal-free
                    :criterion/description (msg/t :criterion/temporal-free)}]})

(def ^{:stratum 0} ^:private judges
  "One criterion fn per gate criterion, in gate order."
  [criteria/stable-admission
   criteria/fresh-jvm
   criteria/stage-outcomes
   criteria/stable-children
   criteria/parity
   criteria/refused-before-effect
   criteria/temporal-free])

(def ^{:stratum 0} ^:private fixtures
  {:request          fx/request
   :records          fx/records
   :altered-json     faults/altered-json
   :refused-requests faults/refused-requests
   :stage-cases      faults/stage-cases})

(defn ^{:stratum 0} observe
  "Everything the criteria judge, for the workspace at `root`. `run-fresh`
   runs the plan's JSON in another process, given the JSON and a directory:
   `runs/run-in-fresh-jvm`, or a stand-in."
  [root run-fresh]
  (let [admitted (plan/admit fx/request nil)
        backend  (files/with-temp-dir (partial runs/run-through-backend admitted))]
    {:pid       (.pid (java.lang.ProcessHandle/current))
     :admission (probes/admission)
     :local     (files/with-temp-dir (partial runs/run-through-local-api admitted))
     :backend   backend
     :fresh     (files/with-temp-dir (partial run-fresh (:json backend)))
     :stages    (probes/stage-outcomes)
     :spawned   (probes/spawned-again)
     :refusals  (files/with-temp-dir probes/refusals)
     :packs     (files/with-temp-dir
                  (fn [dir]
                    {:local  (workspace/run-pack-on dir :local)
                     :remote (workspace/run-pack-on dir :remote)}))
     :temporal  (workspace/temporal-mentions root workspace/generic-paths)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} scenario
  "The gate's ScenarioOutput from what `observe` gathered."
  [observed]
  {:scenario/fixtures fixtures
   :scenario/config   {:scanned-paths workspace/generic-paths}
   :scenario/results  (mapv #(% observed) judges)})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main
  "Run the gate on the workspace in the current directory, print its
   summary, and exit with its exit code. The arguments are the command that
   repeats the run."
  [& command]
  (let [observed-scenario #(scenario (observe "." runs/run-in-fresh-jvm))
        result            (qualification/run-gate! gate observed-scenario {:command (vec command)})]
    (run! println (qualification/summary-lines result))
    (shutdown-agents)
    (System/exit (qualification/exit-code result))))

(comment
  (map :criterion/status (:scenario/results (scenario (observe "." runs/run-in-fresh-jvm)))))
