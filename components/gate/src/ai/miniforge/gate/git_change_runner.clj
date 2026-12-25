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
(ns ai.miniforge.gate.git-change-runner
  "Where one of `git-change`'s commands runs, under a deadline its caller
   gives: through the governed run's executor in the capsule, or on the
   host under `subprocess/run-bounded`. `git-change/run` reads the result.
   A namespace of its own because stratum lint allows three layers per
   file."
  (:require [ai.miniforge.gate.shell-quote :as shell-quote]
            [ai.miniforge.subprocess.interface :as subprocess]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} in-capsule
  "ARGV's {:exit :out} through CTX's :execution/execute-fn, in
   :execution/capsule-workdir when present, under TIMEOUT-MS; nil when the
   executor marks the result timed out, at the top or in :data."
  [ctx argv timeout-ms]
  (let [wd (get ctx :execution/capsule-workdir)
        r  ((get ctx :execution/execute-fn) (get ctx :execution/executor) (get ctx :execution/environment-id)
            (shell-quote/command-line argv)
            (cond-> {:timeout-ms timeout-ms} wd (assoc :workdir wd)))]
    (when-not (or (get r :timed-out?) (get-in r [:data :timed-out?]))
      {:exit (get-in r [:data :exit-code] (if (:ok? r) 0 1))
       :out  (str (get-in r [:data :stdout] ""))})))

(defn- ^{:stratum 0} on-host
  "`subprocess/run-bounded`'s result for ARGV under TIMEOUT-MS, in CTX's
   :execution/worktree-path when present and with :execution/git-env as
   the whole environment when present. It has an :exit only when the
   command exited."
  [ctx argv timeout-ms]
  (let [dir (get ctx :execution/worktree-path)
        env (get ctx :execution/git-env)]
    (subprocess/run-bounded argv (cond-> {:timeout-ms timeout-ms}
                                   dir (assoc :dir (str dir))
                                   env (assoc :env env)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} attempt
  "ARGV's result where CTX's checkout is (`in-capsule` or `on-host`), or
   nil when running it throws. An InterruptedException sets the thread's
   interrupt flag again."
  [ctx argv timeout-ms]
  (try+
    (if (get ctx :execution/execute-fn)
      (in-capsule ctx argv timeout-ms)
      (on-host ctx argv timeout-ms))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      nil)
    (catch Exception _ nil)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (attempt {} ["git" "--version"] 1000)
  :leave-this-here)
