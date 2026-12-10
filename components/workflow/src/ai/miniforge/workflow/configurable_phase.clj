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
(ns ai.miniforge.workflow.configurable-phase
  "The two ways a configurable workflow runs a phase: through a
   caller-provided handler, or through an agent's inner loop."
  (:require
   [ai.miniforge.loop.interface :as loop]
   [ai.miniforge.workflow.agent-factory :as factory]
   [ai.miniforge.workflow.configurable-result :as results]
   [ai.miniforge.workflow.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} missing-phase-handler-message
  [handler-key]
  (messages/t :configurable/missing-phase-handler {:handler-key handler-key}))

(defn ^{:stratum 0} execute-agent-loop
  "Run PHASE-CONFIG's agent through its inner loop; a throw becomes a failed result."
  [phase-config exec-state execution-context]
  (let [phase-agent-instance (factory/create-agent-for-phase phase-config execution-context)
        task (factory/create-task-for-phase phase-config exec-state execution-context)
        generate-fn (factory/create-generate-fn phase-agent-instance execution-context)
        repair-fn (factory/create-repair-fn phase-agent-instance execution-context)
        max-iterations (get-in phase-config [:phase/inner-loop :max-iterations] 5)
        loop-context (assoc execution-context
                            :max-iterations max-iterations
                            :repair-fn repair-fn)]
    (try
      (loop/run-simple task generate-fn loop-context)
      (catch Exception exception
        (results/loop-exception-result exception)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute-handler-phase
  "Execute a phase using a caller-provided handler from :phase-handlers context."
  [phase-config exec-state execution-context]
  (let [handler-key (:phase/handler phase-config)
        handler (get (:phase-handlers execution-context) handler-key)
        message (missing-phase-handler-message handler-key)]
    (if handler
      (handler phase-config exec-state execution-context)
      {:success? false
       :artifacts []
       :errors [(results/phase-error :missing-phase-handler
                                     message
                                     {:phase (:phase/id phase-config)
                                      :handler handler-key})]
       :metrics results/zero-metrics})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (execute-handler-phase {:phase/id :acquire :phase/handler :etl/acquire} {} {})
  :leave-this-here)
