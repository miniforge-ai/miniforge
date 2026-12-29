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
(ns ai.miniforge.release-executor.interface
  "Public API for the release-executor component.

   Provides release phase execution for creating PRs from code artifacts.
   This component is extracted to avoid circular dependencies between
   workflow and phase components."
  (:require
   [ai.miniforge.git-env.interface :as git-env]
   [ai.miniforge.release-executor.core :as core]
   [ai.miniforge.release-executor.config-listing :as config-listing]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.metadata :as metadata]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.publication :as publication]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.shell :as shell]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} release-branch-name
  "Return the stable release branch for [run-id task-id description].
   Root workflows use nil task-id. Retries resolve the same branch."
  metadata/release-branch-name)

(def ^{:stratum 0} usable-token?
  "True when a GitHub token is a string, not blank, with no NUL, CR or LF:
   the rule the release executor applies where the token becomes GH_TOKEN."
  push-auth/usable-token?)

(def ^{:stratum 0} publish-committed-release
  "Publish a prepared commit without a post-push amend. The product owns document policy."
  publication/publish-committed-release)

;; Main execution function
(def ^{:stratum 0} execute-release-phase
  "Execute the release phase.

   Arguments:
   - workflow-state - Workflow state with :workflow/artifacts
   - context        - Execution context with :worktree-path, :logger, etc.
   - opts           - Options with :releaser (optional)

   Returns:
   {:success? bool
    :artifacts [release-artifact]
    :errors []
    :metrics {...}}

   Example:
     (execute-release-phase workflow-state
                            {:worktree-path \"/path/to/repo\"
                             :create-pr? false}
                            {:releaser my-releaser-agent})"
  pipeline/execute-release-phase)

(def ^{:stratum 0} prepare-release
  "First half of the release: metadata, branch and commit, nothing pushed.
   Arguments as execute-release-phase. Success carries :prepared, the
   plain-data input publish-release takes."
  core/prepare-release)

(def ^{:stratum 0} publish-release
  "Second half of the release: push the prepared branch and open the PR.
   Args: [prepared context], `prepared` a prepare-release result's
   :prepared. Returns a result as execute-release-phase."
  pipeline/publish-release)

;; Git operations (for testing and advanced use)
(def ^{:stratum 0} check-gh-auth!
  "Check if GitHub CLI is available and authenticated.
   Returns {:available? bool :authenticated? bool :error string}"
  git/check-gh-auth!)

(def ^{:stratum 0} create-branch!
  "Create a new git branch from main.
   Returns {:success? bool :branch string :base-branch string :error string}"
  git/create-branch!)

;; Git child-process environment
(def ^{:stratum 0} repository-env-vars
  "The variables that bind a git command to one repository (what `git
   rev-parse --local-env-vars` prints). Every git call the release and
   fix-loop paths make drops them, so it acts on the worktree it runs in."
  git-env/repository-env-vars)

(def ^{:stratum 0} without-repository-env
  "`env` (a map) without `repository-env-vars`. Args: [env]."
  git-env/without-repository-env)

(def ^{:stratum 0} trace-env-var?
  "True for git's tracing variables (GIT_TRACE, GIT_TRACE_*, GIT_TRACE2*,
   GIT_CURL_VERBOSE), which can write a credential to a log. Args:
   [var-name]."
  shell/trace-env-var?)

(def ^{:stratum 0} local-git-env
  "This process's environment without `repository-env-vars`, for a git
   child process. Args: []."
  shell/local-git-env)

(def ^{:stratum 0} run-bounded
  "Run argv `args` with a deadline, prompts off and empty stdin by default
   (`ai.miniforge.release-executor.shell/run-bounded`): {:exit :out :err},
   or, once the deadline killed the process and its descendants, exit 124
   with :timed-out? true. An interrupt kills them too, and a thread already
   interrupted starts nothing: either way exit `interrupted-exit-code` with
   :interrupted? true and an :anomaly, the thread's interrupt flag set. It
   throws only when the process cannot start. Args: [args opts]; opts :dir
   :env :extra-env :in :out :timeout-ms :no-trace?."
  shell/run-bounded)

(def ^{:stratum 0} drain-grace-ms
  "How long `run-bounded` waits for a stopped process's output readers,
   after :timeout-ms, before it cancels them
   (`ai.miniforge.release-executor.shell/drain-grace-ms`)."
  shell/drain-grace-ms)

(def ^{:stratum 0} interrupted-exit-code
  "`run-bounded`'s :exit for a call an interrupt ended or kept from
   starting."
  shell/interrupted-exit-code)

(def ^{:stratum 0} pinned-object-args
  "Global git options that pin what an object id names and what a walk
   from it reaches: replace refs, the commit-graph file and pack bitmaps
   off. Used with `pinned-object-env` by `push-commit!`, and by the fix
   loop's staging, commit and reads of the commit it pushes."
  git/pinned-object-args)

(def ^{:stratum 0} pinned-object-env
  "GIT_GRAFT_FILE=/dev/null, the environment half of `pinned-object-args`."
  git/pinned-object-env)

(def ^{:stratum 0} commit-changes!
  "Commit staged changes. Args: [worktree-path message].
   Returns {:success? bool :commit-sha string :error string}"
  git/commit-changes!)

(def ^{:stratum 0} push-branch!
  "Push branch to remote. Args: [worktree-path branch], plus optional
   github-token. Returns {:success? bool :error string}"
  git/push-branch!)

(def ^{:stratum 0} push-commit!
  "Push a commit, by its full id, to a remote branch that origin reports at
   the commit `expected` (a lease), with what an id names pinned
   (`pinned-object-args`), no pre-push hook, push signing, tags or
   submodules, reading objects only from `store`'s :objects directory and
   parents only down to the commits its :shallow file lists. Refused
   while the repository's own config sets a hook key, or when git cannot
   list that config: the listing fails, is interrupted, or runs past
   `ai.miniforge.release-executor.git/config-list-timeout-ms`. At
   `expected` git does not check that the commit descends from it; the
   caller pushes only a commit whose one parent is `expected`, or its rebase.
   Args: [worktree-path sha branch github-token git-args store expected].
   Returns {:success? bool :error string}"
  git/push-commit!)

(def ^{:stratum 0} repository-config-keys
  "{:success? true :config/keys [...]}, the keys the repository's own
   config (local and worktree scopes, included files counted) sets, or a
   failure that says why git could not list that config. Args:
   [worktree-path git-args] or [worktree-path git-args limit-ms]."
  config-listing/repository-config-keys)

(def ^{:stratum 0} hook-key?
  "Whether a config key, as `git config --list` gives it, sets up a hook
   (hook.<name>.command, .event or .enabled). Args: [k]."
  config-listing/hook-key?)

(def ^{:stratum 0} config-hooks-failure
  "Nil when the repository's own config sets no hook key, else a failure
   that names the keys, or says why git could not list that config: the
   check `push-commit!` makes, for a caller that runs git before it.
   Args: [worktree-path git-args], or [worktree-path git-args limit-ms] to
   end the listing sooner. Returns {:success? false :error string}, with
   the keys as :config/hook-keys when the config sets any."
  git/config-hooks-failure)

(def ^{:stratum 0} remote-branch-sha!
  "The commit origin's branch names, via `git <git-args> ls-remote`.
   Args: [worktree-path branch github-token & [git-args]].
   Returns {:success? true :sha sha-or-nil} (nil: no such branch), or a
   failure when origin cannot be asked or its fetch and push URLs differ.
   Reading those URLs is local and has a deadline: a read past it fails
   with :timed-out?, an interrupted one with :interrupted? and the
   thread's interrupt flag set."
  git/remote-branch-sha!)

(def ^{:stratum 0} create-pr!
  "Create a PR using gh CLI.
   Returns {:success? bool :pr-number int :pr-url string :error string}"
  git/create-pr!)
