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
  "The agent CLI processes the llm client runs. Its exit (SIGINT, SIGTERM,
   System/exit) stops each with everything it started; re-parented to init,
   an agent would keep spending tokens and writing to the run's worktree.
   An agent started in a session of its own also has what is left of its
   process group stopped when it exits, however it exits."
  (:require
   [ai.miniforge.llm.protocols.impl.llm-client.group-stops :as group-stops]
   [ai.miniforge.llm.protocols.impl.llm-client.process-registry :as process-registry]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]
   [ai.miniforge.subprocess.interface :as subprocess]
   [babashka.fs :as fs]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0
           :doc "The registry miniforge's exit hook stops."}
  registry
  (process-registry/registry))

(defn- ^{:stratum 0} exit-stop-grace-ms
  []
  (settings/client-default [:agent-process :exit-stop-grace-ms]))

(defn- ^{:stratum 0} session-launcher
  []
  (let [launcher (settings/client-default
                  [:agent-process :session-launcher (System/getProperty "os.name")])]
    (when (some-> launcher first fs/which)
      launcher)))

(defn- ^{:stratum 0} in-own-session
  "`builder` run through `launcher` (`session-launcher`), when there is
   one. A terminal's Ctrl-C signals miniforge's whole process group; an
   agent in it could exit before the exit stop runs, orphaning children
   that ignore SIGINT."
  ^ProcessBuilder [launcher ^ProcessBuilder builder]
  (if launcher
    (.command builder ^java.util.List (into launcher (.command builder)))
    builder))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stop-group-on-exit!
  "When `process`, started in a session of its own, exits, stop what is
   left of its group (`group-stops/start!`), finishing `stop`, the group
   stop enrolled at its launch. The callback first records the instant it
   saw the exit as the leader's :exited, which `subprocess/stop-group!`
   needs to show the members are the agent's."
  [^Process process stop]
  (let [leader (subprocess/group-leader process)
        grace  (exit-stop-grace-ms)]
    (.thenRun (.onExit process)
              ^Runnable #(group-stops/start! stop (some-> leader (assoc :exited (Instant/now))) grace))))

(defn- ^{:stratum 1} launch!
  "`process-registry/start!` for `builder`, with group stop `stop`, when
   there is one, finished if the start throws: no agent is left for it to
   stop."
  ^Process [builder stop]
  (try+
    (process-registry/start! registry builder)
    (catch Object _
      (some-> stop group-stops/finish!)
      (throw+))))

(defonce ^{:stratum 1 :private true} exit-hook
  (delay
    (.addShutdownHook (Runtime/getRuntime)
                      (Thread. ^Runnable #(do (process-registry/stop-registered! registry (exit-stop-grace-ms))
                                              (group-stops/await! (exit-stop-grace-ms)))
                               "llm-agent-exit-stop"))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Start `builder`'s agent CLI process in a session of its own where the OS
   has a launcher, registered until it exits; the first start installs the
   exit hook. Once miniforge's exit has begun this starts nothing and throws
   an :anomalies/interrupted anomaly.

   Started in a session of its own, the agent leads a process group, and
   when it exits, normally or not, what is left in that group is stopped
   (`group-stops/start!`): once it has exited, its children are no longer
   listed as its descendants, so the failure paths' tree stop does not
   reach them. A child that started a session of its own is not stopped.
   That stop is enrolled (`group-stops/enroll!`) before the agent is
   registered, so miniforge's exit, which stops the registered agents and
   then waits for the enrolled stops, cannot fall between the agent
   leaving the registry and its group stop beginning."
  ^Process [builder]
  @exit-hook
  (let [launcher (session-launcher)
        stop     (when launcher (group-stops/enroll!))
        process  (launch! (in-own-session launcher builder) stop)]
    (when stop
      (stop-group-on-exit! process stop))
    process))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (process-registry/processes registry)
  :leave-this-here)
