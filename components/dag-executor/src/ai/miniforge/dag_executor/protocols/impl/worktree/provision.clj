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
   threads, with a branch retry, and done by a governed run's deadline
   when it has one. A worktree that cannot be made on its task branch at
   its base fails, naming the base; only a governed run's placeholder may
   fall back to a detached HEAD, and its result says so."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as process]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [ai.miniforge.dag-executor.protocols.impl.worktree :as worktree]
   [ai.miniforge.dag-executor.protocols.impl.worktree.base :as base]
   [ai.miniforge.dag-executor.protocols.impl.worktree.config :as settings]
   [ai.miniforge.dag-executor.protocols.impl.worktree.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.worktree.paths :as paths]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.dag-executor.protocols.impl.worktree.submodules :as submodules]
   [ai.miniforge.resource-cleanup.interface :as cleanup])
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

(defn- ^{:stratum 0} remove-attempt!
  "Remove what a `git worktree add` of WORKTREE-NAME at WORKTREE-PATH may
   have left: the directory, its entry and the task branch. An add killed
   before git cleans up leaves the entry locked, and prune skips a locked
   entry, so it is unlocked first. unlock and `branch -D` fail, harmlessly,
   when there is nothing to remove. Not bounded: it runs even past the
   deadline."
  [repo-path worktree-path worktree-name]
  (worktree/run-shell "rm" "-rf" worktree-path)
  (worktree/run-git "-C" repo-path "worktree" "unlock" worktree-path)
  (worktree/run-git "-C" repo-path "worktree" "prune")
  (worktree/run-git "-C" repo-path "branch" "-D" worktree-name))

(defn- ^{:stratum 0} add-attempts
  "The arguments of each `git worktree add` `create-empty-worktree` tries,
   in order: the task branch at BASE-SHA, the same again after removing
   what the first left, and, with DETACHED-FALLBACK?, a detached HEAD.
   With no BASE-SHA there is no task-branch attempt: git 2.54 reads
   `-b <task> <path> <name>`, for a <name> only a remote has, as making
   and checking out a local <name> instead of <task>, and exits 0."
  [worktree-name worktree-path base-sha detached-fallback?]
  (cond-> []
    base-sha           (into (repeat 2 ["-b" worktree-name worktree-path base-sha]))
    detached-fallback? (conj ["--detach" worktree-path])))

(defn- ^{:stratum 0} made
  "The ok result for the worktree ATTEMPT made at WORKTREE-PATH for
   BRANCH at BASE, `base/resolve-base`'s. One made at a detached HEAD is not
   at the base: its :base-sha is nil, and its :fallback names the base and
   GIT-ERROR, why the task branch was not made."
  [worktree-path branch {:keys [base-sha base-source]} attempt git-error]
  (result/ok (if (= "--detach" (first attempt))
               {:worktree-path worktree-path
                :base-sha      nil
                :base-ref      branch
                :fallback      {:kind :detached-head :base-ref branch :reason (str/trim (str git-error))}}
               {:worktree-path worktree-path
                :base-sha      base-sha
                :base-source   base-source
                :base-ref      branch})))

(defn- ^{:stratum 0} branch-failure
  "The error for a worktree that could not be made on its task branch
   WORKTREE-NAME at BRANCH, whose sha is BASE-SHA, after both
   `git worktree add -b` attempts failed with GIT-ERROR. A BASE-SHA of nil
   is a base that resolved neither as given nor on origin; its error names
   the REMOTES when the repo has some and none is origin. A missing base,
   a locked task-branch ref and any other failure each have their own
   code. The ref's lock, which a git killed
   while creating the branch leaves, is named and left for the operator to
   remove. Finding it ends by DEADLINE-MS. An interrupt before or during
   that lookup is :exec-interrupted, with the thread's flag kept, and no
   lookup starts once the flag is set."
  [{:keys [repo-path worktree-name branch base-sha remotes git-error deadline-ms]}]
  (let [data    (cond-> {:base-ref branch :task-branch worktree-name :git-error git-error}
                  remotes (assoc :remotes remotes))
        git-dir (when (and base-sha (not (.isInterrupted (Thread/currentThread))))
                  (deadline/git-by deadline-ms "-C" repo-path "rev-parse" "--path-format=absolute" "--git-common-dir"))
        lock    (when (some-> git-dir :exit zero?)
                  (io/file (str/trim (:out git-dir)) "refs" "heads" (str worktree-name ".lock")))]
    (cond
      (not base-sha)
      (result/err :worktree-base-missing (base/missing-text branch repo-path remotes) data)

      (.isInterrupted (Thread/currentThread))
      (result/err :exec-interrupted (messages/t :worktree/create-interrupted {:task-branch worktree-name}) data)

      (and lock (.exists ^java.io.File lock))
      (result/err :worktree-branch-locked
                  (messages/t :worktree/branch-locked {:task-branch worktree-name :lock (str lock)})
                  (assoc data :lock (str lock)))

      :else
      (result/err :worktree-create-failed
                  (messages/t :worktree/branch-create-failed
                              {:task-branch worktree-name :branch branch :error (str/trim (str git-error))})
                  data))))

(defn- ^{:stratum 0} interrupted?
  "True when the `git worktree add` that returned ADDED was interrupted:
   the timed runner returns exit 130 with the thread's flag set again."
  [added]
  (or (= process/interrupted-exit-code (:exit added))
      (.isInterrupted (Thread/currentThread))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} create-empty-worktree
  "Create a git worktree for the task. `create-worktree` holds
   worktree-lock around it, to prevent concurrent git config.lock
   conflicts when multiple sub-workflows acquire environments
   simultaneously. The legacy /tmp worktree check also runs inside the lock so
   at most one thread emits the advisory warning at a time.

   Attempts in order (`add-attempts`):
   1. git worktree add -b <name> <path> <base sha>, when the base
      resolves, as given or on origin (`base/resolve-base`)
   2. Clean up stale branch/directory, unlock and prune a stale entry
      (`remove-attempt!`), and retry step 1
   3. With DETACHED-FALLBACK?, for a governed run's placeholder, whose
      content the capsule does not use: git worktree add --detach <path>,
      at the host's HEAD. Its result has :base-sha nil and a :fallback
      record (`made`). Without it the error names the base
      (`branch-failure`): a task cut from the host's HEAD instead of its
      base would run on the wrong commit with nothing to say so. A base
      that does not resolve fails here with no `git worktree add` run.

   What a failed attempt left (a task branch, a directory, a worktree
   entry) is removed before the next attempt starts or the error returns
   (`remove-attempt!`). A task-branch ref's lock is left.

   DEADLINE-MS bounds resolving the base and each `git worktree add`
   (`deadline/git-by`). Once it has passed no attempt starts, and the error
   is :timeout, whose :cause is the last failed add's error, when an add
   failed.

   An interrupt while resolving the base ends provisioning before any add
   or removal starts: :exec-interrupted, with the thread's flag kept, as
   for the lock (`create-worktree`). The timed rev-parse returns exit 130
   with the flag set, and resolves no sha.

   An interrupted add ends the attempts: what it left is removed with the
   thread's interrupt flag clear (`cleanup/after-failure!`), then its
   InterruptedException is thrown with the flag set, as the submodules'
   is.

   `archive-bundle!` makes a branch at HEAD before bundling a detached
   worktree."
  [base-path repo-path worktree-name branch {:keys [deadline-ms detached-fallback?]}]
  (paths/check-legacy-tmp-worktrees!)
  (let [worktree-path (str base-path "/" worktree-name)
        base          (base/resolve-base repo-path branch deadline-ms)
        base-sha      (:base-sha base)]
    (paths/ensure-directory base-path)
    (loop [[attempt & more] (add-attempts worktree-name worktree-path base-sha detached-fallback?)
           tried            0
           git-error        nil]
      (cond
        (deadline/past? deadline-ms)
        (if git-error
          (deadline/passed (:error (result/err :worktree-create-failed git-error)))
          (deadline/passed))

        (and (zero? tried) (.isInterrupted (Thread/currentThread)))
        (result/err :exec-interrupted (messages/t :worktree/base-interrupted {:branch branch}))

        (and (nil? attempt) detached-fallback?)
        (result/err :worktree-create-failed git-error)

        (nil? attempt)
        (branch-failure {:repo-path repo-path :worktree-name worktree-name :branch branch
                         :base-sha base-sha :remotes (:remotes base) :git-error git-error
                         :deadline-ms deadline-ms})

        :else
        (let [added (apply deadline/git-by deadline-ms "-C" repo-path "worktree" "add" attempt)]
          (cond
            (zero? (:exit added))
            (made worktree-path branch base attempt
                  (or git-error (base/missing-text branch repo-path (:remotes base))))

            (interrupted? added)
            (cleanup/after-failure! (InterruptedException. (str (:err added)))
                                    #(remove-attempt! repo-path worktree-path worktree-name))

            :else
            (do (remove-attempt! repo-path worktree-path worktree-name)
                (recur more (inc tried) (:err added)))))))))

(defn- ^{:stratum 1} by-deadline
  "RESULT, a step of `create-worktree` for WORKTREE-NAME, or the :timeout
   error once DEADLINE-MS has passed. A worktree it made is removed first
   (`remove-attempt!`); a step that failed has removed its own, and its
   error is the timeout's cause."
  [result deadline-ms repo-path worktree-name]
  (cond
    (not (deadline/past? deadline-ms)) result
    (result/ok? result) (do (remove-attempt! repo-path (get-in result [:data :worktree-path]) worktree-name)
                            (deadline/passed))
    (= :timeout (get-in result [:error :code])) result
    :else (deadline/passed (:error result))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-worktree
  "Create the task worktree and populate its pinned recursive submodules.
   Initialization failures return an error before the executor hands it to an agent.
   OPTS' :deadline-ms, a governed run's (N11 §2.2), or nil: every wait
   ends by it, for the lock, resolving the base, `git worktree add` and the
   submodules, and a worktree that is not ready is still cleaned up. The
   deadline is checked again before the submodules start, between their
   checkout and its verification, and after they finish. Past it the
   error is :timeout, whose :cause is the error of a step it ended. An
   interrupt while waiting for the lock or resolving the base is
   :exec-interrupted, and one during `git worktree add` or the submodules
   is thrown. OPTS' :detached-fallback? lets a governed run's placeholder
   fall back to a detached HEAD (`create-empty-worktree`)."
  [base-path repo-path worktree-name branch {:keys [deadline-ms] :as opts}]
  (if-not (deadline/lock-by! worktree-lock deadline-ms)
    (if (.isInterrupted (Thread/currentThread))
      (result/err :exec-interrupted (messages/t :worktree/lock-interrupted))
      (deadline/passed))
    (try
      (let [configured (settings/submodule-timeout-ms)]
        (-> (create-empty-worktree base-path repo-path worktree-name branch opts)
            (by-deadline deadline-ms repo-path worktree-name)
            (result/and-then #(submodules/initialize! repo-path
                                                      (deadline/submodule-timeout-ms configured deadline-ms)
                                                      deadline-ms %))
            (by-deadline deadline-ms repo-path worktree-name)))
      (finally
        (.unlock ^ReentrantLock worktree-lock)))))
