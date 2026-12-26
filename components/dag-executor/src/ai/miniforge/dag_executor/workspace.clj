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
(ns ai.miniforge.dag-executor.workspace
  "Git-based workspace persistence shared by Docker and K8s executors.

   Provides persist and restore functions that take an exec-fn (command
   executor for the environment) and delegate the git operations. Each
   executor implementation constructs its own exec-fn and passes it here.

   OSS tier uses git push/fetch. Fleet tier will add object store
   (S3/GCS/MinIO) as an alternative persistence backend."
  (:require
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} safe-branch?
  "Branch names that start with '-' are parsed by git as options even in arg-vector
   mode (no shell involved). Reject them before invoking any git subcommand.
   Non-string values are also invalid — argv elements must be Strings."
  [branch]
  (and (string? branch) (not (str/blank? branch)) (not (str/starts-with? branch "-"))))

(defn- ^{:stratum 0} fetch-cmd
  "git fetch of `branch` from `remote`. A fetch from a URL updates no
   remote-tracking ref by itself, so the refspec writes
   refs/remotes/origin/<branch> for the checkout that follows."
  [remote branch]
  (if (= "origin" remote)
    ["git" "fetch" "origin" branch]
    ["git" "fetch" remote (str "+refs/heads/" branch ":refs/remotes/origin/" branch)]))

(defn- ^{:stratum 0} failed-step
  "Why the step failed, or nil: the error message when exec-fn returned
   a result/err, the stderr when the exit code is non-zero. A nil step
   (skipped) or a result without an exit code (older stubs and shells)
   is trusted."
  [r fallback]
  (cond
    (nil? r) nil
    (result/err? r) (or (get-in r [:error :message]) fallback)
    (not (zero? (get-in r [:data :exit-code] 0))) (get-in r [:data :stderr] fallback)
    :else nil))

;; The capsule's workdir mount is not always the capsule user's: Podman
;; rejects uid= on a tmpfs, so there the workdir is a root-owned tmpfs while
;; the capsule runs as uid 1000.
(defn ^{:stratum 0} safe-workdir-env
  "`env`, a string->string env, plus one git config entry in command scope
   (GIT_CONFIG_COUNT / GIT_CONFIG_KEY_n / GIT_CONFIG_VALUE_n) that sets
   safe.directory to `workdir` and to nothing wider. git refuses a worktree
   another user owns (the CVE-2022-24765 check); the exact path keeps that
   check for every other directory. The entry is numbered after env's
   GIT_CONFIG_COUNT, else `image-env`'s, so the entries either sets stay in
   effect. An empty or non-numeric count counts as 0."
  [env image-env workdir]
  (let [n (or (parse-long (get (merge image-env env) "GIT_CONFIG_COUNT" "")) 0)]
    (assoc env
           "GIT_CONFIG_COUNT" (str (inc n))
           (str "GIT_CONFIG_KEY_" n) "safe.directory"
           (str "GIT_CONFIG_VALUE_" n) workdir)))

(defn- ^{:stratum 0} exact-ref-sha
  "The sha of one `git ls-remote` LINE, `<sha>\\t<ref>`, when its ref is
   exactly TARGET and its sha is not empty; nil otherwise."
  [target line]
  (let [[sha ref] (str/split line #"\t" 2)]
    (when (= ref target)
      (not-empty sha))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ls-remote-sha
  "The parser behind the interface's `ls-remote-sha`, whose docstring holds
   the contract. Nil output reads as empty."
  [out branch]
  (some (partial exact-ref-sha (str "refs/heads/" branch))
        (str/split-lines (str out))))

(defn ^{:stratum 1} git-restore!
  "Restore workspace via git fetch + checkout.

   Arguments:
   - exec-fn: (fn [cmd] -> result-map) — executes a command in the environment;
              cmd may be a string (passed to sh -c) or a vector (exec'd directly,
              no shell — preferred for user-supplied values to avoid injection)
   - opts: {:branch string, :remote string}; :remote is the remote name or
           URL to fetch from (default \"origin\")

   Returns result monad with {:restored? bool :commit-sha string :branch string}"
  [exec-fn {:keys [branch remote] :or {branch "task/unknown" remote "origin"}}]
  (if (not (safe-branch? branch))
    (result/err :invalid-branch (str "Branch must be a non-empty string not starting with '-': " (pr-str branch)))
    (try
      (let [fetch-r (exec-fn (fetch-cmd remote branch))]
        (if-let [e (failed-step fetch-r "git fetch failed")]
          (result/err :restore-fetch-failed e)
          (let [co-r (exec-fn ["git" "checkout" branch])]
            (if-let [e (failed-step co-r "git checkout failed")]
              (result/err :restore-checkout-failed e)
              (let [sha-r (exec-fn "git rev-parse HEAD")]
                (if-let [e (failed-step sha-r "git rev-parse failed")]
                  (result/err :restore-sha-failed e)
                  (result/ok {:restored? true
                              :commit-sha (str/trim (get-in sha-r [:data :stdout] ""))
                              :branch branch})))))))
      (catch Exception e
        (result/err :restore-failed (.getMessage e))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} git-persist!
  "Persist workspace via git commit + push.

   Arguments:
   - exec-fn: (fn [cmd] -> result-map) — executes a command in the environment;
              cmd may be a string (passed to sh -c) or a vector (exec'd directly,
              no shell — preferred for user-supplied values to avoid injection)
   - opts: {:branch string, :message string, :remote string, :push? bool}
     :remote is the remote name or URL to push to (default \"origin\").
     :push? false commits without pushing (default true). A later call
     with :push? true pushes whenever the remote's `refs/heads/<branch>`
     is not HEAD -- a held commit, or a branch never created there --
     even when the worktree is clean. A call with :push? false runs no
     remote command: with a clean worktree it reports HEAD held back
     ({:persisted? true :pushed? false}), and its caller, which knows the
     commit it last pushed, decides whether that is new.

   Returns result monad with {:persisted? bool :pushed? bool :commit-sha
   string :branch string}. A pushing call with a clean worktree whose
   remote branch is at HEAD returns {:persisted? false :no-changes? true
   :on-remote? true} with HEAD as :commit-sha.
   Every git step's exit code is checked: a failed commit or push that
   still reported :persisted? true was a silent loss of work."
  [exec-fn {:keys [branch message remote push?]
            :or {branch "task/unknown" message "phase checkpoint" remote "origin" push? true}}]
  (if (not (safe-branch? branch))
    (result/err :invalid-branch (str "Branch must be a non-empty string not starting with '-': " (pr-str branch)))
    (try
      (let [add-r (exec-fn "git add -A")
            ;; Nothing else runs after a failed stage: it is the error.
            staged? (not (failed-step add-r ""))
            status-r (when staged? (exec-fn "git status --porcelain"))
            has-changes? (seq (str/trim (get-in status-r [:data :stdout] "")))
            ;; Before any push, ask the remote where the destination branch is
            ;; (empty when it does not exist). A clean worktree still owes a
            ;; push when that is not HEAD: a commit an earlier :push? false call
            ;; held back, one the agent made itself, or a branch never created.
            ;; The remote, not the remote-tracking refs: HEAD reachable from
            ;; another branch (the base, a parent task) says nothing about this
            ;; one. A held persist never asks: it runs no remote command.
            remote-r (when (and push? staged? (not (failed-step status-r "")))
                       (exec-fn ["git" "ls-remote" remote (str "refs/heads/" branch)]))
            ;; ls-remote-sha performs an exact ref-column match so a decoy ref
            ;; that merely ends with refs/heads/<branch> is ignored.
            remote-sha (or (ls-remote-sha (get-in remote-r [:data :stdout] "") branch) "")
            head-r (when (and staged? (not has-changes?) (not (failed-step status-r ""))
                              (not (failed-step remote-r "")))
                     (exec-fn "git rev-parse HEAD"))
            head (str/trim (get-in head-r [:data :stdout] ""))
            pending-r (or (when (failed-step remote-r "") remote-r) head-r)
            pending? (and push? head-r (not (failed-step head-r "")) (not= remote-sha head))]
        (cond
          (failed-step add-r "") (result/err :persist-add-failed (failed-step add-r "git add failed"))
          (failed-step status-r "") (result/err :persist-status-failed (failed-step status-r "git status failed"))
          ;; Not knowing whether a held commit is owed is not "nothing to do".
          (failed-step pending-r "") (result/err :persist-pending-failed (failed-step pending-r "git ls-remote failed"))
          (and (not has-changes?) (not push?))
          (result/ok {:persisted? true :pushed? false :commit-sha head :branch branch})
          (and (not has-changes?) (not pending?))
          (result/ok {:persisted? false :no-changes? true :on-remote? true :commit-sha head :branch branch})
          :else
          ;; Unsigned: a scratch-worktree commit must not depend on the
          ;; operator's signing agent (see worktree tier commit-staged!).
          (let [commit-r (when has-changes?
                           (exec-fn ["git" "-c" "commit.gpgsign=false" "commit" "-m" (str message)]))
                ;; Only a fresh checkpoint commit may replace the remote branch
                ;; (a re-acquired capsule re-clones from the base while an
                ;; earlier attempt's branch exists), and only from the state
                ;; just read: --force-with-lease on that SHA, empty meaning
                ;; "must not exist". With nothing new to commit the push is
                ;; plain: a missing branch or a local-ahead history goes up,
                ;; while a remote that moved ahead or diverged rejects it.
                push-r (when (and push? (not (failed-step commit-r "")))
                         (exec-fn (if has-changes?
                                    ["git" "push" (str "--force-with-lease=" branch ":" remote-sha)
                                     remote (str "HEAD:" branch)]
                                    ["git" "push" remote (str "HEAD:" branch)])))
                sha-r (when (and (not (failed-step commit-r ""))
                                 (or (not push?) (and push-r (not (failed-step push-r "")))))
                        (exec-fn "git rev-parse HEAD"))]
            (cond
              (failed-step commit-r "") (result/err :persist-commit-failed (failed-step commit-r "git commit failed"))
              (failed-step push-r "")   (result/err :persist-push-failed (failed-step push-r "git push failed"))
              (failed-step sha-r "")    (result/err :persist-sha-failed (failed-step sha-r "git rev-parse failed"))
              :else (result/ok {:persisted? true
                                :pushed? (boolean push?)
                                :commit-sha (str/trim (get-in sha-r [:data :stdout] ""))
                                :branch branch})))))
      (catch Exception e
        (result/err :persist-failed (.getMessage e))))))
