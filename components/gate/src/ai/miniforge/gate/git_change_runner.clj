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
(ns ai.miniforge.gate.git-change-runner
  "Where one of `git-change`'s commands runs, under a deadline its caller
   gives: through the governed run's executor in the capsule, or on the
   host under `subprocess/run-bounded`, with the call's ending as
   run-bounded's :outcome either way. `git-change/run` reads the result. A
   namespace of its own because stratum lint allows three layers per
   file."
  (:require [ai.miniforge.gate.shell-quote :as shell-quote]
            [ai.miniforge.subprocess.interface :as subprocess]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} capsule-opts
  "The executor's opts: TIMEOUT-MS, and CTX's :execution/capsule-workdir
   when present."
  [ctx timeout-ms]
  (let [wd (get ctx :execution/capsule-workdir)]
    (cond-> {:timeout-ms timeout-ms} wd (assoc :workdir wd))))

(defn- ^{:stratum 0} timed-out?
  "True when the executor marks R timed out. Every executor marks it at
   the top level."
  [r]
  (boolean (get r :timed-out?)))

(defn- ^{:stratum 0} capsule-exit
  "R's exit code, or nil when the executor gives none."
  [r]
  (get-in r [:data :exit-code]))

(defn- ^{:stratum 0} capsule-out
  "R's stdout, or empty when the executor gives none."
  [r]
  (str (get-in r [:data :stdout] "")))

(defn- ^{:stratum 0} host-opts
  "run-bounded's opts: TIMEOUT-MS, CTX's :execution/worktree-path as :dir
   and its :execution/git-env as the whole environment, each when present."
  [ctx timeout-ms]
  (let [dir (get ctx :execution/worktree-path)
        env (get ctx :execution/git-env)]
    (cond-> {:timeout-ms timeout-ms}
      dir (assoc :dir (str dir))
      env (assoc :env env))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} in-capsule
  "ARGV's result through CTX's :execution/execute-fn under TIMEOUT-MS, in
   `subprocess/run-bounded`'s terms: {:outcome :exited :exit :out}, or an
   ending that is not an exit. Every executor marks a timeout
   (`:timed-out?`), Kubernetes' pod lookup included, and reports an
   interrupt as a result with the thread's flag set again (exit 130 or an
   error). The OCI and Kubernetes executors mark their output limit
   (`:output-limit?`). The worktree executor cuts its output short and
   keeps the exit instead, and governed runs, the only ones with an
   executor here, refuse it. A result with no exit code, an executor's
   error, did not start."
  [ctx argv timeout-ms]
  (let [execute! (get ctx :execution/execute-fn)
        r        (execute! (get ctx :execution/executor) (get ctx :execution/environment-id)
                           (shell-quote/command-line argv) (capsule-opts ctx timeout-ms))
        exit     (capsule-exit r)
        out      (capsule-out r)]
    (cond
      (timed-out? r)                          {:outcome :timed-out}
      (.isInterrupted (Thread/currentThread)) {:outcome :interrupted}
      (get r :output-limit?)                  {:outcome :overflowed}
      (nil? exit)                             {:outcome :not-started}
      :else                                   {:outcome :exited :exit exit :out out})))

(defn- ^{:stratum 1} on-host
  "`subprocess/run-bounded`'s result for ARGV under `host-opts`. It has an
   :exit only when the command exited."
  [ctx argv timeout-ms]
  (subprocess/run-bounded argv (host-opts ctx timeout-ms)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} attempt
  "ARGV's result where CTX's checkout is (`in-capsule` or `on-host`). On an
   interrupted thread it starts nothing and gives {:outcome :interrupted},
   as it does when an InterruptedException ends the call, which sets the
   thread's interrupt flag again. Nil when running it throws another
   Exception. slingshot's try+ matches an ex-info by its data, not its
   class, so an ex-info is not caught here (the host path throws none)."
  [ctx argv timeout-ms]
  (if (.isInterrupted (Thread/currentThread))
    {:outcome :interrupted}
    (try+
      (if (get ctx :execution/execute-fn)
        (in-capsule ctx argv timeout-ms)
        (on-host ctx argv timeout-ms))
      (catch InterruptedException _
        (.interrupt (Thread/currentThread))
        {:outcome :interrupted})
      (catch Exception _ nil))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (attempt {} ["git" "--version"] 1000)
  :leave-this-here)
