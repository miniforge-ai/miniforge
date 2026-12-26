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
(ns ai.miniforge.dag-executor.protocols.impl.worktree.deadline
  "A governed run's deadline (N11 §2.2), an epoch millisecond, applied to
   worktree provisioning: the wait for its lock, resolving the base,
   `git worktree add`, and the submodule timeout. nil means no deadline,
   and nothing changes."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.worktree :as worktree]
   [ai.miniforge.dag-executor.protocols.impl.worktree.config :as settings]
   [ai.miniforge.dag-executor.result :as result])
  (:import
   (java.util.concurrent TimeUnit)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ms-left
  "Milliseconds until DEADLINE-MS."
  [deadline-ms]
  (- deadline-ms (System/currentTimeMillis)))

(defn ^{:stratum 0} past?
  "True when there is a DEADLINE-MS and it has passed."
  [deadline-ms]
  (boolean (some-> deadline-ms (<= (System/currentTimeMillis)))))

(defn ^{:stratum 0} passed
  "The error for provisioning that the deadline ended: :timeout, with the
   catalog text, and CAUSE, the error of the step it ended, when there is one."
  ([] (result/err :timeout (messages/t :worktree/deadline-passed)))
  ([cause] (result/err :timeout (messages/t :worktree/deadline-passed) {:cause cause})))

(defn ^{:stratum 0} git-options
  "`worktree/run-git`'s leading options for a provisioning git bounded by
   TIMEOUT-MS. Under a DEADLINE-MS the call is :strict?, so its reads and
   the stop of a process still running end at that bound, not up to a
   second or two past it (`run-runtime-timed`): provisioning holds the
   worktree lock. A git still running then gets :term-grace-ms after
   SIGTERM (`settings/git-term-grace-ms`) to remove its lock files before
   SIGKILL, and runs with :git-config (`settings/strict-git-config`),
   which `worktree/run-git` passes as `-c` options: no automatic gc or
   maintenance and no fsmonitor. Every strict provisioning git takes its
   options from here. Without a deadline, only the timeout."
  [timeout-ms deadline-ms]
  (cond-> {:timeout-ms timeout-ms}
    deadline-ms (assoc :strict? true
                       :term-grace-ms (settings/git-term-grace-ms)
                       :git-config (settings/strict-git-config))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} git-bound
  "`git-options` for a provisioning call that ends by DEADLINE-MS, with
   the time left as its timeout, at least 1 ms: the process runner reads
   0 as no bound. nil without a deadline."
  [deadline-ms]
  (when deadline-ms
    (git-options (max 1 (ms-left deadline-ms)) deadline-ms)))

(defn ^{:stratum 1} submodule-timeout-ms
  "CONFIGURED, the submodule timeout from config, cut to the time left
   before DEADLINE-MS, and at least 1 ms: the process runner reads 0 as
   no bound."
  [configured deadline-ms]
  (if deadline-ms
    (max 1 (min configured (ms-left deadline-ms)))
    configured))

(defn ^{:stratum 1} lock-by!
  "Take LOCK, waiting no later than DEADLINE-MS when given. True when
   taken; false past the deadline or on an interrupt, whose flag is kept
   for the caller."
  [^ReentrantLock lock deadline-ms]
  (if-not deadline-ms
    (do (.lock lock) true)
    (try
      (and (not (past? deadline-ms))
           (.tryLock lock (ms-left deadline-ms) TimeUnit/MILLISECONDS))
      (catch InterruptedException _
        (.interrupt (Thread/currentThread))
        false))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} add-git
  "`worktree/run-git` for a `git worktree add`, which ends by DEADLINE-MS
   when given (`git-bound`); past it the command does not run and exits
   124, as a timed-out one does. The timeout is at least 1 ms: the process
   runner reads 0 as no bound. Cleanup commands are not bounded: they run
   even past the deadline."
  [deadline-ms & args]
  (cond
    (nil? deadline-ms)  (apply worktree/run-git args)
    (past? deadline-ms) {:exit 124 :out "" :err (messages/t :worktree/deadline-passed)}
    :else               (apply worktree/run-git (git-bound deadline-ms) args)))

(comment ::worktree-deadline)
