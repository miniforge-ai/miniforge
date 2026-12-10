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
(ns ai.miniforge.agent.protocols.impl.specialized
  "Implementation functions for specialized agents.

   These functions implement the logic for the FunctionalAgent record."
  (:require
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.response.interface :as response]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

;; Helper functions for cycle-agent
(defn ^{:stratum 0} handle-first-iteration
  "Handle the first iteration: invoke the agent and validate output.
   Returns either the successful result or continues to repair loop."
  [agent context input max-iterations]
  (let [result ((:invoke-fn agent) context input)]
    (if (= :error (:status result))
      result
      (let [validation ((:validate-fn agent) (:output result))]
        (if (:valid? validation)
          result
          (if (>= 0 max-iterations)
            {:status :error
             :output (:output result)
             :errors (:errors validation)
             :message "Max repair iterations reached"}
            {:continue-repair true
             :iteration 1
             :output (:output result)}))))))

(defn ^{:stratum 0} handle-repair-iteration
  "Handle a repair iteration: validate output and attempt repair if needed.
   Returns either success, error, or continuation signal."
  [agent current-output iteration max-iterations context]
  (let [validation ((:validate-fn agent) current-output)]
    (if (:valid? validation)
      {:status :success :output current-output}
      (if (>= iteration max-iterations)
        {:status :error
         :output current-output
         :errors (:errors validation)
         :message "Max repair iterations reached"}
        (let [repair-result ((:repair-fn agent) current-output (:errors validation) context)]
          (if (= :error (:status repair-result))
            repair-result
            {:continue-repair true
             :iteration (inc iteration)
             :output (:output repair-result)}))))))

;; Protocol implementations for FunctionalAgent
(defn ^{:stratum 0} invoke-impl
  "Implementation of invoke protocol method for FunctionalAgent."
  [agent task context]
  (let [role (:role agent)
        logger (:logger agent)
        invoke-fn (:invoke-fn agent)
        start-time (System/currentTimeMillis)]
    (try+
      (log/debug logger :agent :agent/invoke-started
                 {:data {:role role :task-type (:task/type task)}})
      (let [result (invoke-fn context task)]
        (log/info logger :agent :agent/invoke-completed
                  {:data {:role role
                          :duration-ms (- (System/currentTimeMillis) start-time)
                          :status (:status result)}})
        result)
      (catch Error _
        (throw+))
      ;; `Object` also matches ex-info, which an `Exception` selector misses.
      (catch Object _
        (let [e (:throwable &throw-context)
              duration-ms (- (System/currentTimeMillis) start-time)]
          (log/error logger :agent :agent/invoke-failed
                     {:message (ex-message e)
                      :data {:role role :duration-ms duration-ms}})
          ;; A role that threw (the stall watchdog's or a run stop's
          ;; interrupt, a stream read failure) left no usage report, though
          ;; its LLM call may have run for minutes: its usage is unknown,
          ;; not zero (#2378).
          (response/error e {:data (assoc (ex-data e) :role role)
                             :metrics {:usage-unavailable? true}
                             :duration-ms duration-ms}))))))

(defn ^{:stratum 0} validate-impl
  "Implementation of validate protocol method for FunctionalAgent."
  [agent output _context]
  ((:validate-fn agent) output))

(defn ^{:stratum 0} repair-impl
  "Implementation of repair protocol method for FunctionalAgent."
  [agent output errors context]
  (let [role (:role agent)
        logger (:logger agent)
        repair-fn (:repair-fn agent)]
    (log/debug logger :agent :agent/repair-started
               {:data {:role role :error-count (count (if (map? errors) (vals errors) errors))}})
    (let [result (repair-fn output errors context)]
      (log/info logger :agent :agent/repair-completed
                {:data {:role role :status (:status result)}})
      result)))

;------------------------------------------------------------------------------ Layer 1

;; Orchestration functions
(defn ^{:stratum 1} cycle-agent-impl
  "Execute a full invoke-validate-repair cycle on a specialized agent.
   Returns the final result after up to max-iterations of repair attempts."
  [agent context input max-iterations]
  (loop [iteration 0
         current-output nil]
    (let [result (if (zero? iteration)
                   (handle-first-iteration agent context input max-iterations)
                   (handle-repair-iteration agent current-output iteration max-iterations context))]
      (if (:continue-repair result)
        (recur (:iteration result) (:output result))
        result))))
