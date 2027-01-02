;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.sandbox.inspection-checks
  "Test entry point for the opt-in inspection review."
  (:require
   [clojure.test :as test]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} suites
  '[ai.miniforge.sandbox.agent-inspection-integration-test
    ai.miniforge.sandbox.local-session-integration-test
    ai.miniforge.sandbox-mcp.session-test
    ai.miniforge.sandbox-mcp.stdio-test
    ai.miniforge.sandbox-mcp.tools-test
    ai.miniforge.sandbox-admission.delegation-test
    ai.miniforge.sandbox-admission.independence-test
    ai.miniforge.sandbox-admission.delegated-decision-test
    ai.miniforge.sandbox-admission.lease-window-test
    ai.miniforge.sandbox-lifecycle.inspection-test])

(defn- ^{:stratum 0} passed? [result]
  (and (pos? (:test result)) (pos? (:pass result)) (test/successful? result)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} -main
  "Exit unsuccessfully on a missing, empty or failing suite."
  [& _]
  (println "Synthetic Sandbox checks only. Host configuration and activation remain separate.")
  (doseq [suite suites] (require suite))
  (let [results (mapv test/run-tests suites)]
    (println (reduce + (map :test results)) "tests across" (count results) "suites")
    (shutdown-agents)
    (when-not (every? passed? results) (System/exit 1))))
