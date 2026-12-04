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
(ns ai.miniforge.llm.protocols.impl.llm-client.process-registry
  "A registry of the processes started through it that have not exited. Its
   stop closes it, then stops each with everything it started; a closed
   registry starts nothing, so no process escapes a stop already under way."
  (:require
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.subprocess.interface :as subprocess]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} registry
  []
  (atom {:closed? false :processes #{}}))

(defn ^{:stratum 0} processes
  [reg]
  (:processes @reg))

(defn- ^{:stratum 0} deregister!
  [reg process]
  (swap! reg update :processes disj process))

(defn- ^{:stratum 0} close!
  "Holds the lock `start!` holds, so a start under way finishes
   registering first and none begins after."
  [reg]
  (locking reg
    (swap! reg assoc :closed? true)))

(defn- ^{:stratum 0} tree-stop-thread!
  "A plain thread, not a `future`: the agent pool rejects work once
   `shutdown-agents` has run, as the CLI may do before it exits."
  [process grace-ms]
  (doto (Thread. ^Runnable #(subprocess/stop-tree! process grace-ms)
                 "llm-agent-tree-stop")
    (.start)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stop-trees!
  "Stop each process in `processes` that is still alive, with every process
   it started: SIGTERM, then SIGKILL for what is left, each phase waiting up
   to `grace-ms`. All are stopped at once, so the stop takes at most twice
   `grace-ms` however many there are."
  [processes grace-ms]
  (->> processes
       (filter #(.isAlive ^Process %))
       (mapv #(tree-stop-thread! % grace-ms))
       (run! #(.join ^Thread %))))

(defn- ^{:stratum 1} register!
  "Registered before the exit callback is attached: a process that already
   exited runs it at once and is not left behind in the registry."
  [reg ^Process process]
  (swap! reg update :processes conj process)
  (.thenRun (.onExit process) #(deregister! reg process))
  process)

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stop-registered!
  "Close `reg`, then `stop-trees!` every process registered in it."
  [reg grace-ms]
  (close! reg)
  (stop-trees! (processes reg) grace-ms))

(defn ^{:stratum 2} start!
  "Start `builder`'s process, registered in `reg` until it exits. Once `reg`
   is closed this starts nothing and throws an :anomalies/interrupted
   anomaly: the stop that closed it could not see the new process."
  ^Process [reg ^ProcessBuilder builder]
  (locking reg
    (when (:closed? @reg)
      (response/throw-anomaly! :anomalies/interrupted
                               (msg/t :agent-process.system/exit-in-progress)
                               {}))
    (register! reg (.start builder))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (let [reg (registry)]
    (start! reg (ProcessBuilder. ["sleep" "60"]))
    (stop-registered! reg 1000)
    (processes reg))
  :leave-this-here)
