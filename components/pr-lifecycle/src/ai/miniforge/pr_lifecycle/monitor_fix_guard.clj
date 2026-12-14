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
(ns ai.miniforge.pr-lifecycle.monitor-fix-guard
  "Whether the PR monitor may start a change-request fix. The fix loop
   writes and commits in the monitor's worktree and then pushes the PR's
   head branch by name, so the worktree must have that branch checked out,
   with no uncommitted or untracked files but the implementer's session
   checkpoint (the implementer collects every other dirty file into its
   fix), at exactly the PR's polled head commit or the commit this
   monitor pushed on top of it (an earlier fix this cycle).
   Any other commit could be unpublished local history the push would
   publish. A matching name alone is not enough either: a fork's PR from
   its own `main` would then commit onto, and push to, this repository's
   `main`. Git runs without the variables that bind it to another
   repository, as the fix loop's own git commands do."
  (:require
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.fix-config :as fix-config]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.schema.interface :as schema]
   [babashka.process :as process]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.io RandomAccessFile]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git-output
  "Trimmed stdout of `git args` run in `dir`, or nil when git fails. The
   environment is `release/local-git-env`: an inherited GIT_DIR or
   GIT_WORK_TREE would otherwise point git at another repository. No
   hook, fsmonitor included, runs (`git-dir/hooks-disabled-args`)."
  [dir & args]
  (let [{:keys [exit out]} (apply process/sh {:dir (str dir) :env (release/local-git-env)}
                                  "git" (concat git-dir/hooks-disabled-args args))]
    (when (zero? exit)
      (str/trim out))))

(def ^{:stratum 0} checkpoint-exclusion
  "Pathspec that leaves the implementer's session checkpoint
   (`agent/session-checkpoint-path`, relative to the worktree the
   implementer runs in) out of a `git status` run there. With only
   exclusions, git reports the rest of the tree as with no pathspec."
  (str ":(exclude)" agent/session-checkpoint-path))

(def ^{:stratum 0} lock-file-name
  "The fix lock's file in the worktree's git dir (`with-fix-lock`)."
  "miniforge-pr-monitor-fix.lock")

;; Fix lock files this process holds. Closing any channel on a file drops the
;; process's OS lock on it, so a file held here is never opened a second time.
(defonce ^{:stratum 0} held-locks (atom #{}))

(defn ^{:stratum 0} pushed-head
  "The commit this monitor pushed to the PR in `pr-info` on top of the
   head it polled, or nil. `state` is the monitor state."
  [state pr-info]
  (let [{:keys [polled pushed]} (get-in state [:fix-heads (:pr/number pr-info)])]
    (when (= polled (:pr/sha pr-info))
      pushed)))

(defn ^{:stratum 0} record-pushed-head
  "`state` noting that this monitor pushed `sha` to the PR in `pr-info`
   on top of the head it polled."
  [state pr-info sha]
  (assoc-in state [:fix-heads (:pr/number pr-info)] {:polled (:pr/sha pr-info) :pushed sha}))

(defn ^{:stratum 0} refuse
  "Log the refusal `message-key` (with `params`) and return it as a fix
   handler result carrying `data` and :reason `reason`."
  [logger reason message-key params data]
  (let [message (messages/system-t message-key params)]
    (when logger
      (log/warn logger :pr-monitor (keyword "handler" (name reason))
                {:message message :data data}))
    (schema/failure :fix message (assoc data :reason reason))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record-refusal
  "The handler result refusing a change-request fix while the monitor's
   worktree is quarantined or has no approved git configuration
   (`fix-trust/record-refusal`), after logging it; nil when neither, or
   when the monitor has no generate-fn. Reads no git: checked before the
   fix lock, whose git dir lookup is a git command."
  [{:keys [worktree-path generate-fn logger]} pr-info]
  (when-let [stored (when generate-fn (fix-trust/record-refusal worktree-path))]
    (refuse logger (:reason stored) (:message-key stored) (:params stored)
            (assoc (:data stored) :pr-number (:pr/number pr-info)))))

(defn ^{:stratum 1} checked-out-branch
  "{:branch :sha} checked out in `worktree-path`, or nil when git cannot
   say."
  [worktree-path]
  (let [branch (git-output worktree-path "rev-parse" "--abbrev-ref" "HEAD")
        sha (git-output worktree-path "rev-parse" "HEAD")]
    (when (and branch sha)
      {:branch branch :sha sha})))

;; Two monitors of one checkout could otherwise both pass `fix-refusal`
;; before either agent writes, and one would commit and push the other's
;; unfinished edits. The OS drops the lock when its process dies, so a
;; killed monitor leaves nothing to clean up.
(defn ^{:stratum 1} with-fix-lock
  "`(thunk)` holding the fix lock of the monitor's worktree: an OS lock on
   `lock-file-name` in its own git dir, so a linked worktree has its own,
   taken without waiting and released when the thunk returns or throws.
   When another monitor holds it, or git cannot name the git dir, the
   result is a refusal and the thunk does not run."
  [{:keys [worktree-path logger]} pr-info thunk]
  (let [file (some-> (git-output worktree-path "rev-parse" "--absolute-git-dir")
                     (io/file lock-file-name) .getCanonicalPath)
        busy #(refuse logger :worktree-locked :monitor/worktree-locked {:path worktree-path}
                      {:pr-number (:pr/number pr-info)})]
    (if (or (nil? file) (contains? (first (swap-vals! held-locks conj file)) file))
      (busy)
      (try
        (with-open [lock-file (RandomAccessFile. ^String file "rw")]
          ;; Closing the file releases the lock. tryLock throws, not returns
          ;; nil, for a lock this JVM holds through another channel, and
          ;; babashka cannot name that exception's class; any failure to take
          ;; the lock refuses. A lock file that cannot be opened throws, and
          ;; the monitor loop logs it as a cycle error.
          (if (try+ (.tryLock (.getChannel lock-file)) (catch Exception _ nil))
            (thunk)
            (busy)))
        (finally (swap! held-locks disj file))))))

(defn ^{:stratum 1} dirty?
  "True when `worktree-path` has uncommitted changes or untracked files,
   or git cannot say. The implementer's session checkpoint does not count
   (`checkpoint-exclusion`): the implementer rewrites it after every
   session and never puts it in a fix. `--no-literal-pathspecs` keeps the
   exclusion working under GIT_LITERAL_PATHSPECS, which would make it a
   path that matches nothing and every worktree look clean."
  [worktree-path]
  (not= "" (git-output worktree-path "--no-literal-pathspecs" "status" "--porcelain"
                       "--untracked-files=all" "--" checkpoint-exclusion)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fix-refusal
  "Nil when a change-request fix may start for `pr-info`; otherwise the
   handler result (a schema/failure carrying :reason) explaining why not,
   after logging it. `config` is the monitor config (:worktree-path
   :generate-fn :logger); `pushed` is the commit this monitor pushed on
   top of the PR's polled head (`pushed-head`), or nil. The worktree's
   admission (`fix-trust/admission-refusal!`) is checked before `git
   status`, which can run a filter the configuration names, and its
   quarantine and approved record before any git command."
  [{:keys [worktree-path generate-fn logger]} pr-info pushed]
  (let [{branch :pr/branch sha :pr/sha number :pr/number} pr-info
        admission (when generate-fn
                    (fix-trust/admission-refusal!
                     worktree-path (delay (fix-config/snapshot worktree-path (release/local-git-env)))))
        head (when (and generate-fn (not admission)) (checked-out-branch worktree-path))]
    (cond
      (not generate-fn)
      (refuse logger :no-generate-fn :monitor/fix-without-generate-fn {} {})

      admission
      (refuse logger (:reason admission) (:message-key admission) (:params admission)
              (assoc (:data admission) :pr-number number))

      ;; hash-set, not a #{} literal: a literal of two equal values (both
      ;; nil, or a push recorded at the polled head) throws Duplicate key.
      (or (str/blank? branch)
          (not= branch (:branch head))
          (not (contains? (disj (hash-set sha pushed) nil) (:sha head))))
      (refuse logger :worktree-not-on-pr-branch :monitor/worktree-not-on-pr-branch
              {:branch branch :checked-out (:branch head) :sha sha :head (:sha head)
               :path worktree-path}
              {:pr-number number :pr/branch branch :pr/sha sha :checked-out head})

      (dirty? worktree-path)
      (refuse logger :worktree-dirty :monitor/worktree-dirty {:path worktree-path}
              {:pr-number number}))))
