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
(ns ai.miniforge.workflow.dag-one-task
  "Whether landing a DAG's combined output gives the run's checkout the tree
   one task's own checks ran on.

   Two things have to hold. The checkout is exactly the commit the work
   started from. And the commit that lands is one task's implement work,
   with nothing committed after it, so that task's later phases saw what
   lands. A merge of two tasks' branches names no phase, so it is not one.
   Whatever git cannot say counts as no."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.phase.interface.boundary-commit :as boundary-commit]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release-executor]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [ai.miniforge.workflow.dag-one-task-config :as probes-config]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} status-args
  "The `git status` whose output `clean-commit` reads. The options keep
   config from hiding a change. fsmonitor is off because git starts the
   program `core.fsmonitor` names, and a task's worktree shares the config
   that sets it with the host. core.symlinks=true counts a tracked link
   checked out as a plain file as a change, so on a filesystem without
   links every tracked link reads as one. core.trustctime=true and
   core.checkStat=default compare every stat field, so an edit that keeps
   a file's size and modification time is still seen."
  ["-c" "core.fsmonitor=false" "-c" "core.fileMode=true" "-c" "core.symlinks=true"
   "-c" "core.trustctime=true" "-c" "core.checkStat=default"
   "status" "--porcelain=v2" "--branch" "--untracked-files=normal" "--ignore-submodules=none"])

(def ^{:stratum 0} gitlink-args
  "The `git ls-files` whose output `has-gitlink?` reads: every entry of the
   checkout's own index with its mode. It does not open a submodule."
  ["-c" "core.fsmonitor=false" "ls-files" "--stage"])

(def ^{:stratum 0} index-args
  "The `git ls-files` whose output `hides-file?` reads: every tracked file,
   in submodules too, after a letter for its state in the index. Listing
   runs no program a config names. `verified-tree?` runs it only for a
   checkout with no submodule (`has-gitlink?`); `checkout/index-args`
   gives it to the implement phase's probes too."
  ["-c" "core.fsmonitor=false" "ls-files" "-v" "--recurse-submodules"])

(def ^{:stratum 0} replace-refs-args
  "The `git for-each-ref` that prints a replacement ref, if there is one.
   With one, git reads another commit's objects for an id, both in the
   probes and in `land!`, so the tree that lands is not the one the task's
   checks ran on."
  ["for-each-ref" "--count=1" "refs/replace/"])

(defn ^{:stratum 0} phases-args
  "The `git log` that prints the phases whose work SHA holds, from its
   phase trailers, joined by commas. An empty line without one."
  [sha]
  ["log" "-1" "--no-show-signature"
   (str "--format=%(trailers:key=" boundary-commit/phase-trailer-key ",valueonly,separator=%x2C)")
   sha])

(def ^{:stratum 0} implement-phases
  "What `phases-args` prints for a commit that holds implement's work and no
   other phase's."
  (name :implement))

(defn ^{:stratum 0} process-env
  "This process's environment, which `land!`'s git inherits
   (`dag-merge-git/run-git`). A function so tests can supply one."
  []
  (System/getenv))

(defn ^{:stratum 0} clean-commit
  "The commit a checkout is at, read from STATUS, the output of
   `status-args`. Nil when STATUS lists a change: every line that is not a
   `# ` header is one."
  [status]
  (let [lines (str/split-lines status)]
    (when (every? #(str/starts-with? % "# ") lines)
      (some #(second (re-matches #"# branch\.oid (\S+)" %)) lines))))

(defn ^{:stratum 0} has-gitlink?
  "True when INDEX, the output of `gitlink-args`, has a submodule entry
   (mode 160000)."
  [index]
  (boolean (re-find #"(?m)^160000 " index)))

(defn ^{:stratum 0} hides-file?
  "True when INDEX, the output of `index-args`, has a file marked
   assume-unchanged (a lower-case letter) or skip-worktree (S). `git status`
   does not report an edit to one."
  [index]
  (boolean (re-find #"(?m)^[a-zS] " index)))

(defn ^{:stratum 0} probe-timeout-ms
  "How long a probe's git may run: :dag/one-task-git-timeout-ms, cut under
   `merge-git/*deadline-ms*` to the time left before it less
   `release-executor/drain-grace-ms`, so the wait for git's output after a
   stop ends by the deadline too. Nil once that leaves no time."
  []
  (let [limit (:dag/one-task-git-timeout-ms probes-config/probes)]
    (if-let [deadline-ms merge-git/*deadline-ms*]
      (let [left (- deadline-ms (clock/now-ms) release-executor/drain-grace-ms)]
        (when (pos? left) (min limit left)))
      limit)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} git-output
  "What git printed for ARGS in WORKTREE, or nil when it exits non-zero,
   runs past `probe-timeout-ms` or cannot start. With no time left before
   the run's deadline, git does not start, and the answer is nil. An
   interrupt is rethrown. git runs with `release-executor/run-bounded`, the hooks
   directory's hooks off (`pr-lifecycle/hooks-disabled-git-args`), and
   `release-executor/local-git-env`: a git hook exports GIT_DIR and
   GIT_WORK_TREE, and a git that inherits them reads the hook's repository
   instead. GIT_OPTIONAL_LOCKS=0 keeps `status` from writing the refreshed
   index, which would run a post-index-change hook, and no probe fetches a
   missing object (`merge-git/no-lazy-fetch-args`): a git older than 2.45
   refuses the option, and the probe's answer is nil."
  [worktree args]
  (when-let [timeout-ms (probe-timeout-ms)]
    (try+
      (let [{:keys [exit out]}
            (release-executor/run-bounded (into ["git" "-C" (str worktree)]
                                                (concat pr-lifecycle/hooks-disabled-git-args merge-git/no-lazy-fetch-args args))
                                          {:env        (release-executor/local-git-env)
                                           :extra-env  {"GIT_OPTIONAL_LOCKS" "0"}
                                           :timeout-ms timeout-ms})]
        ;; run-bounded sets the thread's flag for an interrupt, and an
        ;; interrupt during its cleanup after the deadline sets it on the
        ;; timed-out result too.
        (when (.isInterrupted (Thread/currentThread))
          (cleanup/propagate! (InterruptedException.)))
        (when (zero? exit) out))
      (catch Object _
        (when-let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
          (cleanup/propagate! fatal))
        nil))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verified-tree?
  "True when landing COMMIT-SHA in WORKTREE gives the tree one task's checks
   ran on. BASE is the merge base of that commit and the checkout; when they
   are the same commit, the tasks changed nothing. The probes run without
   `release-executor/repository-env-vars` and `land!`'s git inherits
   `process-env`, so one of them in it counts as no: the two could then read
   different repositories or objects. So does a replacement ref
   (`replace-refs-args`), and so does a checkout with a submodule
   (`has-gitlink?`), before any probe opens one: a submodule's own config
   would then decide what the probes see."
  [worktree commit-sha base]
  (boolean
   (and (not-any? (set (keys (into {} (process-env)))) release-executor/repository-env-vars)
        (false? (some-> (git-output worktree gitlink-args) has-gitlink?))
        (= base (some-> (git-output worktree status-args) clean-commit))
        (false? (some-> (git-output worktree index-args) hides-file?))
        (= "" (git-output worktree replace-refs-args))
        (or (= base commit-sha)
            (= implement-phases (some-> (git-output worktree (phases-args commit-sha)) str/trim))))))

(comment ::dag-one-task)
