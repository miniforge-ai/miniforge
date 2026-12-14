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
(ns ai.miniforge.etl.qualification.record-outcomes
  "Gate scenario for record outcomes and partial publication (issue 2423).
   Runs 100 records through the ETL entry point into a fake sink service
   and reports one result per acceptance criterion. `bb qualify
   pipeline/record-outcomes` runs `-main`."
  (:require
   [ai.miniforge.etl.qualification.messages :as msg]
   [ai.miniforge.etl.qualification.preflight-runs :refer [with-temp-dir]]
   [ai.miniforge.etl.qualification.record-outcomes-criteria :as criteria]
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]
   [ai.miniforge.etl.qualification.record-outcomes-runs :as runs]
   [ai.miniforge.qualification.interface :as qualification]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} gate
  {:gate/id       :pipeline/record-outcomes
   :gate/title    (msg/t :gate/record-outcomes-title)
   :gate/issue    2423
   :gate/criteria [{:criterion/id          :outcomes/every-record
                    :criterion/description (msg/t :criterion/every-record)}
                   {:criterion/id          :outcomes/by-state
                    :criterion/description (msg/t :criterion/by-state)}
                   {:criterion/id          :outcomes/policy
                    :criterion/description (msg/t :criterion/policy)}
                   {:criterion/id          :outcomes/verdict-or-error
                    :criterion/description (msg/t :criterion/verdict-or-error)}
                   {:criterion/id          :outcomes/receipts
                    :criterion/description (msg/t :criterion/receipts)}
                   {:criterion/id          :outcomes/recovery
                    :criterion/description (msg/t :criterion/recovery)}]})

(def ^{:stratum 0} ^:private judges
  "One criterion fn per gate criterion, in gate order."
  [criteria/every-record
   criteria/by-state
   criteria/policy
   criteria/verdict-or-error
   criteria/receipts
   criteria/recovery])

(defn ^{:stratum 0} observe
  "{fixture-id run} for every fixture. The recoveries run against the same
   service as the run they go on from, every fault against one of its own."
  []
  (let [faults (concat fx/complete-policy fx/broken-validators fx/broken-receipts)]
    (with-temp-dir
      (fn [dir]
        (into (runs/run-in-order dir fx/deliveries)
              (mapcat (fn [{:fixture/keys [id] :as fault}]
                        (runs/run-in-order (io/file dir (name id)) [fault])))
              faults)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} scenario
  "The gate's ScenarioOutput."
  []
  (let [observed (observe)
        fixtures (concat fx/deliveries fx/complete-policy fx/broken-validators fx/broken-receipts)
        packs    (into {} (map (juxt :fixture/id #(runs/pack % "input.edn"))) fixtures)]
    {:scenario/fixtures {:records fx/records :runs (vec fixtures)}
     :scenario/config   {:packs packs}
     :scenario/results  (mapv #(% observed) judges)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main
  "Run the gate, print its summary, and exit with its exit code. The
   arguments are the command that repeats the run."
  [& command]
  (let [result (qualification/run-gate! gate scenario {:command (vec command)})]
    (run! println (qualification/summary-lines result))
    (shutdown-agents)
    (System/exit (qualification/exit-code result))))

(comment
  (map (juxt :criterion/id :criterion/status) (:scenario/results (scenario))))
