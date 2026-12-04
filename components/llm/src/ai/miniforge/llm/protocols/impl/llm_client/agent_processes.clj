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
(ns ai.miniforge.llm.protocols.impl.llm-client.agent-processes
  "The agent CLI processes miniforge runs. Its exit (SIGINT, SIGTERM,
   System/exit) stops each with everything it started; re-parented to init,
   an agent would keep spending tokens and writing to the run's worktree."
  (:require
   [ai.miniforge.llm.protocols.impl.llm-client.process-registry :as process-registry]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0
           :doc "The registry miniforge's exit hook stops."}
  registry
  (process-registry/registry))

(defn- ^{:stratum 0} exit-stop-grace-ms
  []
  (settings/client-default [:agent-process :exit-stop-grace-ms]))

;------------------------------------------------------------------------------ Layer 1

(defonce ^{:stratum 1 :private true} exit-hook
  (delay
    (.addShutdownHook (Runtime/getRuntime)
                      (Thread. ^Runnable #(process-registry/stop-registered! registry (exit-stop-grace-ms))
                               "llm-agent-exit-stop"))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Start `builder`'s agent CLI process, registered until it exits; the first
   start installs the exit hook. Once miniforge's exit has begun this starts
   nothing and throws an :anomalies/interrupted anomaly."
  ^Process [builder]
  @exit-hook
  (process-registry/start! registry builder))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (process-registry/processes registry)
  :leave-this-here)
