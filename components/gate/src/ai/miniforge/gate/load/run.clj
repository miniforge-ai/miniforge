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
(ns ai.miniforge.gate.load.run
  "Run a gate's command where the checkout is, bounded in time and output:
   `run-in-capsule` through :execution/execute-fn in
   :execution/capsule-workdir for governed runs, `run-on-host` in
   :execution/worktree-path otherwise, as `git-change/run` routes git.
   Both return {:exit :out :err :timed-out?}."
  (:require
   [ai.miniforge.gate.shell-quote :as shell-quote]
   [ai.miniforge.subprocess.interface :as subprocess]
   [babashka.process :as process]
   [slingshot.slingshot :refer [try+]])
  (:import (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} output-settle-ms
  "How long an exited run's output readers get to reach end of stream: a
   grandchild still holding a pipe must not hold the gate."
  5000)

(def ^{:stratum 0} stop-grace-ms
  "How long a stopped run gets to exit on SIGTERM before SIGKILL."
  5000)

(def ^{:stratum 0} deadline-exit-code
  "The status dag-executor's execute! reports for a command its in-capsule
   supervisor stopped at the deadline, timeout(1)'s. It sets no :timed-out?."
  124)

(defn ^{:stratum 0} host-options
  "babashka.process options for a host run, in CTX's worktree when set."
  [ctx]
  (let [dir (get ctx :execution/worktree-path)]
    (cond-> {:continue true} dir (assoc :dir (str dir)))))

(defn ^{:stratum 0} await-exit
  "True when JAVA-PROCESS exits within TIMEOUT-MS. Calls STOP! when it is
   still alive after the wait, whether it timed out or was interrupted."
  [^Process java-process timeout-ms stop!]
  (try+
    (.waitFor java-process timeout-ms TimeUnit/MILLISECONDS)
    (finally
      (when (.isAlive java-process) (stop!)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-in-capsule
  "Run ARGV through CTX's executor, which bounds it by TIMEOUT-MS. An
   executor error with no streams keeps its message as :err, and an exit
   of `deadline-exit-code` reads as timed out."
  [ctx argv timeout-ms]
  (let [exec!     (get ctx :execution/execute-fn)
        workdir   (get ctx :execution/capsule-workdir)
        command   (shell-quote/command-line argv)
        opts      (cond-> {:timeout-ms timeout-ms} workdir (assoc :workdir workdir))
        r         (exec! (get ctx :execution/executor) (get ctx :execution/environment-id)
                         command opts)
        exit      (get-in r [:data :exit-code] (if (:ok? r) 0 1))
        timed-out (boolean (or (:timed-out? r) (get-in r [:data :timed-out?])
                               (= deadline-exit-code exit)))]
    {:exit       exit
     :out        (str (get-in r [:data :stdout] ""))
     :err        (str (get-in r [:data :stderr] (get-in r [:error :message] "")))
     :timed-out? timed-out}))

(defn ^{:stratum 1} settled-text
  "DRAIN's text once it reached end of stream or `output-settle-ms` passed."
  [drain]
  (deref (:future drain) output-settle-ms nil)
  (subprocess/cancel-drain! drain)
  (subprocess/drained-text drain))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-on-host
  "Run ARGV on the host. Output past the `subprocess/drain-stream` cap, a
   run past TIMEOUT-MS and an interrupted wait each stop the run and every
   process it started."
  [ctx argv timeout-ms]
  (let [proc         (apply process/process (host-options ctx) argv)
        java-process ^Process (:proc proc)
        stop!        #(subprocess/stop-tree! java-process stop-grace-ms)
        out-drain    (subprocess/drain-stream (:out proc) {:on-overflow stop!})
        err-drain    (subprocess/drain-stream (:err proc) {:on-overflow stop!})
        exited?      (await-exit java-process timeout-ms stop!)]
    {:exit       (when exited? (.exitValue java-process))
     :out        (settled-text out-drain)
     :err        (settled-text err-drain)
     :timed-out? (not exited?)}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (run-on-host {} ["sh" "-c" "echo out; echo err >&2; exit 3"] 1000)
  :leave-this-here)
