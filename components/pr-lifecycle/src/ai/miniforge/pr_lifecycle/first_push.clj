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
(ns ai.miniforge.pr-lifecycle.first-push
  "The commit a PR opens with, and its push to a new branch. An agent
   wrote the files, so the commit is checked and pushed as a fix is."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.branch-rebase.origin-config :as origin-config]
   [ai.miniforge.pr-lifecycle.checked-push :as checked-push]
   [ai.miniforge.pr-lifecycle.fix-commit :as fix-commit]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix-loop]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.origin-tip :as origin-tip]
   [ai.miniforge.release-executor.interface :as release]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} no-commit
  "The all-zero id, as long as commit id `sha`. A push whose lease expects
   it takes effect only while origin has no such branch."
  [sha]
  (str/replace sha #"." "0"))

(defn- ^{:stratum 0} push-addresses
  "dag/ok of the addresses that a push to origin goes to now. Git is asked
   by origin's name: one that has a file of its own is in no list."
  [worktree-path git-env]
  (fix-stage/git-result worktree-path git-env nil "remote" "get-url" "--push" "--all" "origin"))

(defn- ^{:stratum 0} checked-out
  "dag/ok of the commit HEAD names while the worktree has `branch` checked
   out, else dag/err :branch-not-checked-out."
  [worktree-path git-env branch]
  (let [{:keys [head ref]} (fix-head/state worktree-path git-env branch)]
    (if (= (str "refs/heads/" branch) ref)
      (dag/ok head)
      (dag/err :branch-not-checked-out
               (messages/system-t :first-push/branch-not-checked-out {:path worktree-path :branch branch :ref (str ref)})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} same-origin
  "dag/ok while `push-addresses` are still `before`, else dag/err
   :remotes-changed: an agent's file can be one the config includes."
  [worktree-path git-env before]
  (dag/when-let-ok [{now :data} (push-addresses worktree-path git-env)]
    (if (= before now)
      (dag/ok now)
      (dag/err :remotes-changed (messages/system-t :first-push/remotes-changed {:path worktree-path})))))

(defn- ^{:stratum 1} branch-point
  "dag/ok of the commit that `branch`, checked out, names, once origin's
   `base-branch` holds it (`origin-tip/fetched`); else dag/err
   :unpublished-commits, naming those it lacks: a PR from `branch` would
   carry them, and the gates do not read them."
  [worktree-path git-env branch base-branch]
  (let [git (partial fix-stage/git-result worktree-path git-env nil)]
    (dag/when-let-ok [{tip :data}   (origin-tip/fetched worktree-path base-branch)
                      {head :data}  (checked-out worktree-path git-env branch)
                      {extra :data} (git "rev-list" head "--not" tip)]
      (if (str/blank? extra)
        (dag/ok head)
        (dag/err :unpublished-commits
                 (messages/system-t :first-push/unpublished-commits
                                    {:path    worktree-path
                                     :base    base-branch
                                     :commits (str/join ", " (str/split-lines extra))}))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} commit-and-push!
  "Write `artifact`'s files into `worktree-path`, commit them, and only
   them, on `branch` with `message`, and push that commit as origin's new
   branch of that name, once the fix gates pass it (`checked-push/push!`).
   `branch` must be checked out, at a commit origin's `base-branch` holds,
   and origin must not have it yet. It is pushed only while origin is
   pushed to the addresses it was when the base was read. A commit that is
   refused, or whose push fails, stays in the worktree. Nothing is written
   while the checkout's own config defines a hook or picks a program, nor
   committed when it does once the files, one of which it can include, are.
   Returns dag/ok {:commit-sha :branch}, or the dag/err of the step that
   failed: :git-failed when it threw, as when git cannot start."
  [{:keys [worktree-path branch base-branch artifact message logger]}]
  (try+
   (let [git-env (release/local-git-env)]
     (dag/when-let-ok [_              (origin-config/checked worktree-path)
                       {before :data} (push-addresses worktree-path git-env)
                       {base :data}   (branch-point worktree-path git-env branch base-branch)
                       _              (fix-loop/apply-fix-to-worktree worktree-path artifact logger)
                       _              (origin-config/checked worktree-path)
                       {commit :data} (fix-commit/commit! worktree-path branch message (:code/files artifact))
                       _              (same-origin worktree-path git-env before)]
       (checked-push/push! {:worktree-path worktree-path
                            :sha           (:commit-sha commit)
                            :parents       [base]
                            :base          base
                            :branch        branch
                            :expected      (no-commit base)
                            :logger        logger})))
   (catch Exception e (dag/err :git-failed (fix-stage/error-text e)))
   (catch map? _ (dag/err :git-failed (fix-stage/error-text (:throwable &throw-context))))))

;------------------------------------------------------------------------------ Rich Comment
(comment (commit-and-push! {:worktree-path "/path/to/worktree" :branch "task-1" :base-branch "main" :artifact {:code/files []} :message "feat: b"}))
