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
(ns ai.miniforge.dag-executor.protocols.impl.worktree.provision
  "Creating a task worktree with `git worktree add`, serialized across
   threads, with branch-retry and detached-HEAD fallbacks, and done by a
   governed run's deadline when it has one."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.worktree :as worktree]
   [ai.miniforge.dag-executor.protocols.impl.worktree.config :as settings]
   [ai.miniforge.dag-executor.protocols.impl.worktree.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.worktree.paths :as paths]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.dag-executor.protocols.impl.worktree.submodules :as submodules])
  (:import
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private worktree-lock
  "JVM-level lock for git worktree add commands.
   Git uses a config.lock file internally — concurrent worktree adds from
   multiple threads hit this lock and fail silently. Serializing creation at
   the JVM level prevents the conflict. Tasks still run in parallel once their
   worktrees are acquired.

   `check-legacy-tmp-worktrees!` runs inside this lock so that at most one
   thread emits the advisory warning at a time, avoiding duplicated log lines
   in high-parallelism scenarios where all default concurrent slots start
   simultaneously.

   A lock rather than a monitor, so a run with a deadline can stop
   waiting for it (`deadline/lock-by!`)."
  (ReentrantLock.))

(defn- ^{:stratum 0} create-empty-worktree
  "Create a git worktree for the task. `create-worktree` holds
   worktree-lock around it, to prevent concurrent git config.lock
   conflicts when multiple sub-workflows acquire environments
   simultaneously. The legacy /tmp worktree check also runs inside the lock so
   at most one thread emits the advisory warning at a time.
   Each `git worktree add` ends by DEADLINE-MS (`deadline/add-git`); when it has
   passed, the error is :timeout.

   Attempts in order:
   1. git worktree add -b <name> <path> <sha-or-ref>
   2. Clean up stale branch/directory, unlock and prune a stale entry, and
      retry step 1
   3. git worktree add --detach <path> — detached HEAD (last resort)

   Detached HEAD is a real fallback path here, but downstream `archive-bundle!`
   handles it defensively by creating a real branch at HEAD before bundling.
   This one-two punch keeps `git worktree add` failures from cascading into
   broken bundles whose only ref is a bare HEAD."
  [base-path repo-path worktree-name branch deadline-ms]
  (paths/check-legacy-tmp-worktrees!)
  (let [worktree-path (str base-path "/" worktree-name)
        base-sha      (worktree/resolve-branch-sha repo-path branch)
        base-ref      (or base-sha branch)]
    (paths/ensure-directory base-path)
    (let [result (deadline/add-git deadline-ms "-C" repo-path
                          "worktree" "add" "-b" worktree-name
                          worktree-path base-ref)]
      (if (zero? (:exit result))
        (result/ok {:worktree-path worktree-path
                    :base-sha base-sha
                    :base-ref branch})
        ;; Failed — clean up stale branch/directory from a prior run and retry.
        ;; An add killed before git cleans up leaves the entry locked, and
        ;; prune skips a locked entry; unlock fails, harmlessly, when there
        ;; is no lock.
        (do
          (worktree/run-shell "rm" "-rf" worktree-path)
          (worktree/run-git "-C" repo-path "worktree" "unlock" worktree-path)
          (worktree/run-git "-C" repo-path "worktree" "prune")
          (worktree/run-git "-C" repo-path "branch" "-D" worktree-name)
          (let [result2 (deadline/add-git deadline-ms "-C" repo-path
                                 "worktree" "add" "-b" worktree-name
                                 worktree-path base-ref)]
            (if (zero? (:exit result2))
              (result/ok {:worktree-path worktree-path
                          :base-sha base-sha
                          :base-ref branch})
              ;; Still failing — detached HEAD as last resort
              (let [result3 (deadline/add-git deadline-ms "-C" repo-path
                                     "worktree" "add" "--detach"
                                     worktree-path)]
                (if (zero? (:exit result3))
                  (result/ok {:worktree-path worktree-path
                              :base-sha base-sha
                              :base-ref branch})
                  (result/err (if (deadline/past? deadline-ms) :timeout :worktree-create-failed)
                              (:err result3)))))))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create-worktree
  "Create the task worktree and populate its pinned recursive submodules.
   Initialization failures return an error before the executor hands it to an agent.
   DEADLINE-MS, a governed run's (N11 §2.2), or nil: every wait ends by
   it, for the lock, `git worktree add` and the submodules, and a
   worktree that is not ready is still cleaned up. Past it the error is
   :timeout, or the failure of the step it cut short. An interrupt while
   waiting for the lock is :exec-interrupted."
  [base-path repo-path worktree-name branch deadline-ms]
  (if-not (deadline/lock-by! worktree-lock deadline-ms)
    (if (.isInterrupted (Thread/currentThread))
      (result/err :exec-interrupted (messages/t :worktree/lock-interrupted))
      (result/err :timeout (messages/t :worktree/deadline-passed)))
    (try
      (let [configured (settings/submodule-timeout-ms)]
        (-> (create-empty-worktree base-path repo-path worktree-name branch deadline-ms)
            (result/and-then #(submodules/initialize! repo-path
                                                      (deadline/submodule-timeout-ms configured deadline-ms) %))))
      (finally
        (.unlock ^ReentrantLock worktree-lock)))))
