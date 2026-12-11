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
(ns ai.miniforge.pr-lifecycle.fix-loop
  "Automated fix generation for CI failures and review feedback.

   This is the highest-ROI component for automated PR iteration.
   Takes failure context (CI logs, review comments) and generates fixes."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.pr-lifecycle.events :as events]
   [ai.miniforge.pr-lifecycle.fix-config :as fix-config]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-prompt :as fix-prompt]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.pr-lifecycle.github-conversation :as conversation]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.policy-eval.fs :as policy-fs]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.pr-lifecycle.triage :as triage]
   [ai.miniforge.loop.interface :as loop]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.schema.interface :as schema]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Fix context building
(defn ^{:stratum 0} create-fix-context
  "Build context pack for fix generation.

   Arguments:
   - task: Task definition with acceptance criteria
   - pr-info: PR information (branch, SHA, etc.)
   - failure-info: CI/review failure information

   Options:
   - :current-diff - Current PR diff
   - :dependency-artifacts - Artifacts from completed dependencies
   - :previous-fixes - Previous fix attempts (for avoiding repetition)

   Returns context map for the fix agent."
  [task pr-info failure-info & {:keys [current-diff dependency-artifacts previous-fixes]}]
  {:fix/task-id (:task/id task)
   :fix/type (:type failure-info) ; :ci-failure :review-changes :conflict
   :fix/pr-info pr-info

   ;; Failure details
   :fix/failure-summary (:summary failure-info)
   :fix/ci-logs (:logs failure-info)
   :fix/failing-tests (:test-failures failure-info)
   :fix/lint-errors (:lint-errors failure-info)
   :fix/build-errors (:build-errors failure-info)
   :fix/review-comments (:comments failure-info)
   :fix/conflict-files (:conflict-files failure-info)

   ;; Comment metadata for conversation resolution
   :fix/comment-id (:comment-id failure-info)
   :fix/parent-pr-number (:parent-pr-number failure-info)

   ;; Task context
   :fix/acceptance-criteria (:task/acceptance-criteria task)
   :fix/constraints (:task/constraints task)

   ;; Code context
   :fix/current-diff current-diff
   :fix/affected-files (or (:affected-files failure-info)
                           (triage/extract-failing-files failure-info))

   ;; History
   :fix/dependency-artifacts dependency-artifacts
   :fix/previous-fixes (or previous-fixes [])

   :fix/created-at (java.util.Date.)})

;; Fix generation
(defn ^{:stratum 0} blank-logs?
  "True when CI logs (a string or a seq of lines) carry no text."
  [logs]
  (if (string? logs)
    (str/blank? logs)
    (every? str/blank? logs)))

(defn ^{:stratum 0} generate-fix
  "Generate a fix using the inner loop.

   Arguments:
   - fix-context: Context from create-fix-context
   - generate-fn: Generation function for the agent; receives a fix task
     whose :description is fix-prompt/build-fix-prompt of the fix context
   - context: Execution context with :logger etc.

   Options:
   - :gates - Validation gates (default: syntax only)
   - :max-iterations - Max repair iterations (default 3)

   Returns {:success? bool :artifact patch-artifact :metrics {...}}"
  [fix-context generate-fn context & {:keys [_gates max-iterations]
                                       :or {max-iterations 3}}]
  (let [logger (:logger context)
        task {:task/id (:fix/task-id fix-context)
              :task/type :fix
              :description (fix-prompt/build-fix-prompt fix-context)}
        loop-context (merge context
                            {:max-iterations max-iterations
                             :fix-context fix-context})]
    (when logger
      (log/info logger :pr-lifecycle :fix/generating
                {:message "Generating fix"
                 :data {:task-id (:fix/task-id fix-context)
                        :fix-type (:fix/type fix-context)
                        :affected-files (count (:fix/affected-files fix-context))}}))

    ;; Use inner loop for generate → validate → repair cycle
    (loop/run-simple task generate-fn loop-context)))

;; Fix validation
(defn ^{:stratum 0} check-fix
  "Run the gate component's :syntax and :no-secrets gates over
   FIX-ARTIFACT's files and over the changes in WORKTREE-PATH, where the
   agent wrote them, before the fix is written, committed or pushed.
   Both gates read the content of each `:code/files` entry; the inner
   loop's built-in gates read only `:artifact/content`, which an
   implementer's fix does not carry, so they pass it unread. The changes
   are measured from BASE, the PR branch's tip on origin when the fix
   loop started, so what the PR branch already holds is not counted.
   Base refs the artifact names are dropped: an agent could name a
   commit that already holds its credential, which would then read as
   unchanged. Git runs with GIT-ENV as its whole environment, so an
   inherited GIT_DIR or GIT_WORK_TREE cannot point the gates at another
   checkout. The fix loop runs it again on the fix commit's own files
   before the push.
   Returns dag/ok, or dag/err :fix-rejected with each failed gate's
   errors; the secret gate names a file and line, never the match."
  [worktree-path base git-env fix-artifact logger]
  (let [fix-gates [:syntax :no-secrets]
        gate-ctx  {:execution/worktree-path  worktree-path
                   :execution/task-base-refs [base]
                   :execution/git-env        git-env}
        {:keys [passed? failed-gates]}
        (gate/check-gates fix-gates (dissoc fix-artifact :code/base-refs) gate-ctx)]
    (if passed?
      (dag/ok {:gates fix-gates})
      (let [gates   (mapv :gate failed-gates)
            message (messages/system-t :fix/gates-failed
                                       {:gates  (str/join ", " (map name gates))
                                        :errors (str/join "; " (keep :message (mapcat :errors failed-gates)))})]
        (when logger
          (log/warn logger :pr-lifecycle :fix/gates-failed
                    {:message message :data {:gates gates}}))
        (dag/err :fix-rejected message {:gates gates})))))

(defn ^{:stratum 0} refuse-fix
  "Log the refusal `message-key` (with `params`) as a warning and return
   it as a failed fix-loop result carrying `data` and :reason `reason`. A
   reason in `fix-trust/quarantine-reasons` also quarantines the worktree
   at `params`' :path."
  [logger reason message-key params data]
  (let [message (messages/system-t message-key params)
        held (fix-trust/quarantine! (:path params) reason data)]
    (when logger
      (log/warn logger :pr-lifecycle (keyword "fix-loop" (name reason))
                {:message message :data (dissoc data :metrics)})
      (when (anomaly/anomaly? held)
        (log/warn logger :pr-lifecycle :fix-loop/quarantine-failed
                  {:message (messages/system-t :fix/quarantine-failed
                                               {:path (:path params) :error (:anomaly/message held)})})))
    (schema/failure :commit-sha message (assoc data :reason reason))))

;; Fix application
(defn ^{:stratum 0} apply-fix-to-worktree
  "Apply a fix artifact to the git worktree.

   Each `:path` comes from the LLM, so every one is resolved before
   anything touches disk: writes must stay inside the worktree, and a
   `:delete` must name an entry inside it (the policy-eval.fs guards).
   Neither may pass through a symlink (a fix never needs to) or reach the
   worktree's git dir, where a planted hook or config would run on the
   commit that follows. One refused path rejects the whole artifact with
   `:fix-path-traversal`, so a hostile fix writes nothing. Each path is
   resolved again just before its own op, since an earlier op in the
   same artifact changes the tree the later ones are checked against.

   Arguments:
   - worktree-path: Path to git worktree
   - fix-artifact: Code artifact with file changes

   Returns result with applied changes."
  [worktree-path fix-artifact logger]
  (when logger
    (log/info logger :pr-lifecycle :fix/applying
              {:message "Applying fix to worktree"
               :data {:worktree-path worktree-path
                      :file-count (count (:code/files fix-artifact))}}))

  (let [files        (:code/files fix-artifact)
        resolve-path (fn [{:keys [path action]}]
                       (if (= :delete action)
                         (policy-fs/safe-worktree-entry-path worktree-path path)
                         (policy-fs/safe-worktree-path worktree-path path)))
        escaped      (into [] (comp (remove resolve-path) (map :path)) files)
        traversal    (fn [paths]
                       (dag/err :fix-path-traversal
                                (str "Fix paths escape the worktree, pass through a symlink "
                                     "(fixes never need to write through one), "
                                     "or reach its git dir: "
                                     (str/join ", " paths))
                                {:paths paths}))]
    (if (seq escaped)
      (do
        (when logger
          (log/error logger :pr-lifecycle :fix/path-traversal
                     {:message "Rejected fix with paths outside the worktree, through a symlink, or in its git dir"
                      :data {:worktree-path worktree-path :paths escaped}}))
        (traversal escaped))
      (try
        ;; Resolve again right before each op: an earlier op in the same
        ;; artifact changes the tree a later path is checked against.
        (or (reduce (fn [_ {:keys [path content action] :as file}]
                      (if-let [full-path (resolve-path file)]
                        (do (if (= :delete action)
                              (io/delete-file full-path true)
                              ;; :create, :modify, and any other action write the content
                              (spit full-path content))
                            nil)
                        (reduced (traversal [path]))))
                    nil files)
            (dag/ok {:files-modified (count files)
                     :paths (mapv :path files)}))
        (catch Exception e
          (when logger
            (log/error logger :pr-lifecycle :fix/apply-failed
                       {:message "Failed to apply fix"
                        :data {:error (.getMessage e)}}))
          (dag/err :fix-apply-failed (.getMessage e)))))))

(defn ^{:stratum 0} config-guard
  "A `commit-fix` guard: nil while the git configuration of
   `worktree-path`, read with `git-env`, is still `config`; else dag/err
   :fix-git-config-changed with the changed names and `message-key`, the
   refusal to give."
  [worktree-path git-env config message-key]
  (let [changed (fix-config/changed config (fix-config/snapshot worktree-path git-env))]
    (when (seq changed)
      (dag/err :fix-git-config-changed
               (messages/system-t message-key {:path worktree-path :keys (str/join ", " changed)})
               {:changed changed :message-key message-key}))))

(defn ^{:stratum 0} commit-fix
  "Stage the files the fix wrote or deleted and commit them, every git
   command with hooks disabled: the fix just wrote LLM-proposed files, and
   a hook they changed must not run inside the loop. `push-fix` pushes
   the commit once the fix loop has checked it.

   Only `files` are staged, never the whole tree: the worktree can hold
   changes the fix did not make. They are staged and committed under
   git's own index lock (`fix-stage`): the lock file replaces the index
   only after the commit succeeds, so a staging or commit failure leaves
   the index as it was, a retry never commits leftovers, and a concurrent
   git command is never overwritten.

   Arguments:
   - worktree-path: Path to git worktree
   - fix-context: Fix context for commit message
   - branch: The PR branch, for the log
   - files: The applied artifact's `:code/files` (`:path`, `:action`)
   - guard: called with a message key just before staging and again just
     before the commit; a dag/err it returns stops there and is returned
     (`config-guard`)

   Returns result with commit SHA."
  [worktree-path fix-context branch logger files guard]
  (let [fix-type (:fix/type fix-context)
        commit-msg (str "fix: " (case fix-type
                                  :ci-failure "resolve CI failures"
                                  :review-changes "address review feedback"
                                  :conflict "resolve merge conflicts"
                                  "automated fix")
                        "\n\n"
                        "Affected files:\n"
                        (str/join "\n" (map #(str "- " %) (:fix/affected-files fix-context))))]

    (when logger
      (log/info logger :pr-lifecycle :fix/committing
                {:message "Committing fix"
                 :data {:branch branch :fix-type fix-type}}))

    (if-let [stopped (guard :fix/git-config-changed-before-stage)]
      stopped
      (let [staged (fix-stage/stage-files! worktree-path files)
            stopped (when-not (:error staged) (guard :fix/git-config-changed-before-commit))
            commit-result (when-not (or (:error staged) stopped)
                            (release/commit-changes! worktree-path commit-msg
                                                     git-dir/hooks-disabled-args
                                                     {"GIT_INDEX_FILE" (:lock staged)}))]
        (cond
          (:error staged)
          (dag/err :stage-failed (:error staged))

          stopped
          (do (fix-stage/discard-index! staged)
              stopped)

          (not (:success? commit-result))
          (do (fix-stage/discard-index! staged)
              (dag/err :commit-failed (:error commit-result)))

          :else
          (if-let [install-error (fix-stage/install-index! staged)]
            (dag/err :index-update-failed install-error)
            (dag/ok {:commit-sha (:commit-sha commit-result)
                     :branch branch})))))))

(defn ^{:stratum 0} push-fix
  "Push commit `sha` to the PR branch `branch` by its id, with hooks
   disabled: the remote gets that commit and its history, whatever a local
   ref names by then. A plain fast-forward push, so a remote branch that
   moved rejects it. Returns dag/ok, or dag/err :push-failed."
  [worktree-path sha branch]
  (let [push-result (release/push-commit! worktree-path sha branch nil
                                          git-dir/hooks-disabled-args)]
    (if (:success? push-result)
      (dag/ok {:commit-sha sha :branch branch})
      (dag/err :push-failed (:error push-result)))))

;; Conversation follow-up
(defn ^{:stratum 0} resolve-comment-thread
  "Reply to the review comment with the commit the fix pushed to the PR's
   own branch, and optionally resolve the conversation thread.

   Arguments:
   - worktree-path: Path to git worktree
   - fix-context: Fix context with comment metadata
   - commit-sha: SHA of the pushed fix commit
   - logger: Logger instance

   Options:
   - :auto-resolve - Whether to resolve after replying (default true)

   Returns DAG result with reply and resolution status"
  [worktree-path fix-context commit-sha logger & {:keys [auto-resolve]
                                                   :or {auto-resolve true}}]
  (let [comment-id (:fix/comment-id fix-context)
        parent-pr-number (:fix/parent-pr-number fix-context)]

    (if (and comment-id parent-pr-number)
      (do
        (when logger
          (log/info logger :pr-lifecycle :fix/resolving-conversation
                    {:message (messages/system-t :fix/replying-with-commit)
                     :data {:parent-pr parent-pr-number
                            :comment-id comment-id
                            :commit-sha commit-sha
                            :auto-resolve auto-resolve}}))

        (let [result (conversation/reply-and-resolve
                      worktree-path parent-pr-number comment-id
                      (messages/t :fix/fixed-in-commit {:sha commit-sha}) logger
                      :auto-resolve auto-resolve)]
          (when (dag/ok? result)
            (when logger
              (log/info logger :pr-lifecycle :fix/conversation-resolved
                        {:message (messages/system-t :fix/replied-with-commit)
                         :data {:resolved (:resolved (:data result))
                                :reply-url (:reply-url (:data result))}})))
          result))

      ;; No comment metadata - skip the entire conversation follow-up.
      (do
        (when (and logger (or comment-id parent-pr-number))
          (log/debug logger :pr-lifecycle :fix/skipping-resolution
                     {:message (messages/system-t :fix/reply-skipped)
                      :data {:reason (cond
                                       (not comment-id) "no comment-id"
                                       (not parent-pr-number) "no parent-pr-number")}}))
        (dag/ok {:skipped true :reason "missing-metadata"})))))

;------------------------------------------------------------------------------ Layer 1

;; Fix loop orchestration
(defn ^{:stratum 1} run-fix-loop
  "Run the complete fix loop for a failure.

   This is the main entry point for automated fix generation.

   Arguments:
   - task: Task definition
   - pr-info: PR information
   - failure-info: CI/review failure information
   - generate-fn: Agent generation function
   - context: Execution context

   Options:
   - :worktree-path - Path to git worktree (required); generate-fn gets it
     in its context as :execution/worktree-path
   - :max-attempts - Max fix attempts before giving up (default 3)
   - :event-bus - Event bus for publishing events
   - :run-gates-locally - Whether to run gates before push (default true)
   - :auto-resolve-comments - Whether to auto-resolve conversation threads (default true)

   First, before any git command, the worktree must not be quarantined
   (else :fix-quarantined) and must have an approved configuration (else
   :fix-config-unverified, also when it cannot be read; the loop never
   records one), and before any that can run a program the git
   configuration names, its configuration must be the approved one
   (`fix-trust/admission-refusal!`), else :fix-git-config-changed and no
   session (:fix-config-unreadable when git cannot read it), and it may
   hold no entry the fix loop may not run with
   (`fix-config/worktree-helpers`), else :fix-helper-in-worktree.
   The base is pinned when the loop starts: the PR branch's tip on
   origin (`fix-head/remote-tip`). Before each attempt HEAD and the PR
   branch must be at it (`fix-head/state`), else the loop stops as
   :fix-head-moved, naming the commits they hold beyond it: one a failed
   commit step left behind, for example. When origin or HEAD cannot be
   read, no session starts (:fix-head-unreadable). Each generated fix
   passes `check-fix`, measured from the base, before it is written.
   Every session must leave HEAD and the PR branch where they were,
   else :fix-head-moved, and the repository's git config as it was
   (`fix-config/snapshot`), else :fix-git-config-changed naming the
   changed keys: the commit and push would run what it names. The
   config is compared after each session, before the implementer's own
   git commands read the worktree: generate-fn's context carries the
   check as :execution/session-check-fn. A process
   the session left running can still change the worktree before the
   commit, so the config is compared again just before staging and just
   before the commit (`config-guard`), the fix commit must be one commit
   whose only parent is the base (else :fix-head-moved), its files must
   pass the gates again (else :fix-commit-rejected), and the config must
   still be as it was (else :fix-git-config-changed); only then is it
   pushed, by its id. Each refusal leaves what it found in place for the
   operator, and :fix-head-moved and :fix-git-config-changed quarantine
   the worktree (`fix-trust/quarantine!`). The
   gates and these checks run git with `release/local-git-env`, as the
   commit and push do, and read objects without replace refs, as the
   push sends them.

   Returns {:success? bool :commit-sha string :reply-posted? bool
            :attempts int :metrics {...}}. :reply-posted? is true when
   the follow-up replied to the review comment."
  [task pr-info failure-info generate-fn context
   & {:keys [worktree-path max-attempts event-bus _run-gates-locally auto-resolve-comments]
      :or {max-attempts 3 auto-resolve-comments true}}]
  (let [logger (:logger context)
        dag-id (:dag/id context)
        run-id (:run/id context)
        task-id (:task/id task)
        pr-id (:pr/id pr-info)
        branch (:pr/branch pr-info)
        git-env (release/local-git-env)
        ;; Read, only when the worktree is not quarantined, and checked
        ;; against the approved one before any git command that can run
        ;; a program it names: ls-remote can run core.sshCommand.
        snapshot (delay (fix-config/snapshot worktree-path git-env))
        admission (fix-trust/admission-refusal! worktree-path snapshot)
        config (when-not admission @snapshot)
        ;; Run after each session, before the implementer's own git
        ;; commands read the worktree.
        session-check (partial config-guard worktree-path git-env config :fix/git-config-changed)
        ;; Pinned once: every attempt measures from and commits onto the
        ;; PR branch's tip on origin, never the HEAD of the moment.
        tip (when-not admission (fix-head/remote-tip worktree-path branch))
        base (:sha tip)
        ;; The implementer's artifact session reads only
        ;; :execution/worktree-path; without it the session's context tools,
        ;; hook root and snapshot are the process's cwd, not the worktree
        ;; this loop applies and commits the fix in.
        agent-context (cond-> (assoc context :execution/session-check-fn session-check)
                        worktree-path (assoc :execution/worktree-path worktree-path))]

    (when logger
      (log/info logger :pr-lifecycle :fix-loop/starting
                {:message "Starting fix loop"
                 :data {:task-id task-id
                        :pr-id pr-id
                        :failure-type (:type failure-info)
                        :max-attempts max-attempts}}))

    (loop [attempt 1
           previous-fixes []
           total-metrics {:tokens 0 :cost-usd 0.0 :duration-ms 0}]
      (if (> attempt max-attempts)
        ;; Max attempts exceeded
        (do
          (when logger
            (log/warn logger :pr-lifecycle :fix-loop/max-attempts
                      {:message "Fix loop exceeded max attempts"
                       :data {:task-id task-id :attempts attempt}}))
          {:success? false
           :reason :max-attempts-exceeded
           :attempts (dec attempt)
           :metrics total-metrics})

        ;; Try to generate and apply fix
        (let [_ (when logger
                  (log/info logger :pr-lifecycle :fix-loop/attempt
                            {:message (str "Fix attempt " attempt " of " max-attempts)
                             :data {:task-id task-id}}))

              ;; Build fix context
              fix-context (create-fix-context task pr-info failure-info
                                              :previous-fixes previous-fixes)

              ;; HEAD and the PR branch must be at the base before the
              ;; session, and the session must leave them as they are.
              ;; Without a base (refused at admission, or no tip) no git runs.
              before (when base (fix-head/state worktree-path git-env branch))
              ready? (and base before (= base (:head before) (:branch before)))

              ;; Generate fix
              fix-result (when ready? (generate-fix fix-context generate-fn agent-context))
              ;; Read first after the session, and HEAD only when the
              ;; configuration is unchanged.
              config-after (when ready? (fix-config/snapshot worktree-path git-env))
              after (when (and ready? (= config config-after))
                      (fix-head/state worktree-path git-env branch))

              ;; Update metrics
              new-metrics (merge-with + total-metrics
                                      (select-keys (:metrics fix-result)
                                                   [:tokens :cost-usd :duration-ms]))]

          (cond
            admission
            (refuse-fix logger (:reason admission) (:message-key admission) (:params admission)
                        (assoc (:data admission) :attempts 0 :metrics total-metrics))

            (:error tip)
            (refuse-fix logger :fix-head-unreadable :fix/tip-unreadable
                        {:branch branch :path worktree-path :error (:error tip)}
                        {:attempts (dec attempt) :metrics total-metrics})

            (nil? before)
            (refuse-fix logger :fix-head-unreadable :fix/head-unreadable {:path worktree-path}
                        {:attempts (dec attempt) :metrics total-metrics})

            ;; Not reset: the operator inspects what is there.
            (not ready?)
            (let [commits (fix-head/new-commits worktree-path git-env {:head base} before)]
              (refuse-fix logger :fix-head-moved :fix/head-not-at-base
                          {:branch branch :path worktree-path :base base
                           :commits (str/join ", " commits)}
                          {:commits commits :base base :before before :previous-fixes previous-fixes
                           :attempts (dec attempt) :metrics total-metrics}))

            (not= config config-after)
            (let [changed (fix-config/changed config config-after)]
              (refuse-fix logger :fix-git-config-changed :fix/git-config-changed
                          {:path worktree-path :keys (str/join ", " changed)}
                          {:changed changed :attempts attempt :metrics new-metrics}))

            ;; Checked whether or not generation succeeded, so the refusal
            ;; names what the session did.
            (not= before after)
            (let [commits (fix-head/new-commits worktree-path git-env before after)]
              (refuse-fix logger :fix-head-moved :fix/head-moved
                          {:branch branch :path worktree-path :commits (str/join ", " commits)}
                          {:commits commits :before before :after after
                           :attempts attempt :metrics new-metrics}))

            (:success fix-result)
            ;; Fix generated successfully
            (let [artifact (:artifact fix-result)

                  ;; A fix that fails a fix gate is not written,
                  ;; committed or pushed.
                  checked (check-fix worktree-path base git-env artifact logger)

                  ;; Apply fix to worktree
                  apply-result (if (dag/ok? checked)
                                 (apply-fix-to-worktree worktree-path artifact logger)
                                 checked)]

              (if (dag/ok? apply-result)
                ;; Commit, check that the commit is one commit on the
                ;; base whose files pass the gates and that the config is
                ;; as it was, then push it by its id.
                (let [commit-result (commit-fix worktree-path fix-context branch logger
                                                (:code/files artifact)
                                                (partial config-guard worktree-path git-env config))
                      commit-sha (get-in commit-result [:data :commit-sha])
                      found (when commit-sha
                              (fix-head/unpushable-commits worktree-path git-env base commit-sha))
                      files (when (and commit-sha (nil? found))
                              (fix-head/commit-files worktree-path git-env base commit-sha))
                      recheck (cond
                                files (check-fix worktree-path base git-env {:code/files files} logger)
                                (and commit-sha (nil? found))
                                (dag/err :fix-rejected (messages/system-t :fix/commit-unreadable
                                                                          {:sha commit-sha})))
                      config-now (when (dag/ok? recheck)
                                   (fix-config/snapshot worktree-path git-env))
                      push-result (when (and (dag/ok? recheck) (= config config-now))
                                    (push-fix worktree-path commit-sha branch))]
                  (cond
                    (= :fix-git-config-changed (get-in commit-result [:error :code]))
                    (let [{:keys [changed message-key]} (get-in commit-result [:error :data])]
                      (refuse-fix logger :fix-git-config-changed message-key
                                  {:path worktree-path :keys (str/join ", " changed)}
                                  {:changed changed :attempts attempt :metrics new-metrics}))

                    (not (dag/ok? commit-result))
                    (recur (inc attempt)
                           (conj previous-fixes {:attempt attempt
                                                 :error (:error commit-result)})
                           new-metrics)

                    ;; The commit is left in place; a later attempt would
                    ;; push it.
                    found
                    (refuse-fix logger :fix-head-moved :fix/commit-moved
                                {:sha commit-sha :base base :path worktree-path
                                 :commits (str/join ", " found)}
                                {:commits found :unpushed-commit commit-sha :before before
                                 :attempts attempt :metrics new-metrics})

                    (not (dag/ok? recheck))
                    (refuse-fix logger :fix-commit-rejected :fix/commit-rejected
                                {:sha commit-sha :path worktree-path
                                 :error (get-in recheck [:error :message])}
                                {:unpushed-commit commit-sha :before before
                                 :attempts attempt :metrics new-metrics})

                    (not= config config-now)
                    (let [changed (fix-config/changed config config-now)]
                      (refuse-fix logger :fix-git-config-changed :fix/git-config-changed-before-push
                                  {:path worktree-path :sha commit-sha :keys (str/join ", " changed)}
                                  {:changed changed :unpushed-commit commit-sha
                                   :attempts attempt :metrics new-metrics}))

                    ;; The next attempt finds HEAD past the base and stops.
                    (not (dag/ok? push-result))
                    (recur (inc attempt)
                           (conj previous-fixes {:attempt attempt
                                                 :error (:error push-result)})
                           new-metrics)

                    :else
                    (do
                      (when logger
                        (log/info logger :pr-lifecycle :fix-loop/success
                                  {:message "Fix pushed successfully"
                                   :data {:task-id task-id
                                          :attempt attempt
                                          :commit-sha commit-sha}}))

                      ;; Reply with the pushed commit and optionally resolve (non-blocking).
                      ;; The fix is a commit on the PR's own branch, never a separate PR.
                      (let [follow-up
                            (when (:fix/comment-id fix-context)
                              (try
                                (resolve-comment-thread worktree-path fix-context commit-sha logger
                                                        :auto-resolve auto-resolve-comments)
                                (catch Exception e
                                  ;; Unexpected follow-up failures do not fail the fix loop.
                                  (when logger
                                    (log/warn logger :pr-lifecycle :fix-loop/resolution-error
                                              {:message (messages/system-t :fix/follow-up-failed)
                                               :data {:error (.getMessage e)}})))))]

                        ;; Publish fix-pushed event
                        (when event-bus
                          (events/publish! event-bus
                                           (events/fix-pushed dag-id run-id task-id pr-id
                                                              commit-sha
                                                              (:fix/type fix-context))
                                           logger))

                        {:success? true
                         :commit-sha commit-sha
                         :reply-posted? (true? (get-in follow-up [:data :reply-posted]))
                         :attempts attempt
                         :metrics new-metrics}))))

                ;; Gate check or apply failed - retry
                (recur (inc attempt)
                       (conj previous-fixes {:attempt attempt
                                             :error (:error apply-result)})
                       new-metrics)))

            ;; Fix generation failed - retry
            :else
            (recur (inc attempt)
                   (conj previous-fixes {:attempt attempt
                                         :error (:termination fix-result)})
                   new-metrics)))))))

;------------------------------------------------------------------------------ Layer 2

;; Specialized fix functions
(defn ^{:stratum 2} fix-ci-failure
  "Convenience function for fixing CI failures.

   Arguments:
   - task: Task definition
   - pr-info: PR information
   - ci-logs: CI failure logs (string or seq of lines)
   - generate-fn: Agent generation function
   - context: Execution context with :worktree-path

   Without log text there is nothing to fix from, so generate-fn is not
   called and the result is a failure with :reason :ci-logs-unavailable.

   Returns fix result."
  [task pr-info ci-logs generate-fn context]
  (if (blank-logs? ci-logs)
    (schema/failure :commit-sha (messages/system-t :fix/ci-logs-missing)
                    {:reason :ci-logs-unavailable :attempts 0})
    (let [parsed-failure (triage/parse-ci-failure ci-logs)
          failure-info (assoc parsed-failure
                              :type :ci-failure
                              :summary (:actionable-summary parsed-failure)
                              :logs (if (string? ci-logs) ci-logs (str/join "\n" ci-logs)))]
      (run-fix-loop task pr-info failure-info generate-fn context
                    :worktree-path (:worktree-path context)))))

(defn ^{:stratum 2} fix-review-feedback
  "Convenience function for fixing review feedback.

   Arguments:
   - task: Task definition
   - pr-info: PR information
   - review-comments: Actionable review comments
   - generate-fn: Agent generation function
   - context: Execution context with :worktree-path

   Options (from context):
   - :auto-resolve-comments - Whether to auto-resolve conversations (default true)

   Returns fix result."
  [task pr-info review-comments generate-fn context]
  (let [grouped (triage/group-changes-by-file
                 (triage/extract-requested-changes review-comments))
        ;; Extract comment metadata for resolution (take first comment if multiple)
        first-comment (first review-comments)
        comment-id (:comment-id first-comment)
        parent-pr-number (:parent-pr-number first-comment (:pr/id pr-info))
        failure-info {:type :review-changes
                      :summary (str (count review-comments) " requested changes")
                      :comments review-comments
                      :affected-files (mapv :file grouped)
                      :comment-id comment-id
                      :parent-pr-number parent-pr-number}]
    (run-fix-loop task pr-info failure-info generate-fn context
                  :worktree-path (:worktree-path context)
                  :auto-resolve-comments (:auto-resolve-comments context true))))

(defn ^{:stratum 2} fix-merge-conflict
  "Convenience function for fixing merge conflicts.

   Arguments:
   - task: Task definition
   - pr-info: PR information
   - conflicting-files: List of files with conflicts
   - generate-fn: Agent generation function
   - context: Execution context with :worktree-path

   Returns fix result."
  [task pr-info conflicting-files generate-fn context]
  (let [failure-info {:type :conflict
                      :summary (str (count conflicting-files) " files with conflicts")
                      :conflict-files conflicting-files
                      :affected-files conflicting-files}]
    (run-fix-loop task pr-info failure-info generate-fn context
                  :worktree-path (:worktree-path context))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Build fix context for CI failure
  (def task {:task/id (random-uuid)
             :task/acceptance-criteria ["Tests pass" "No lint errors"]})
  (def pr-info {:pr/id 123 :pr/branch "feat/foo" :pr/sha "abc123"})
  (def failure-info {:type :ci-failure
                     :summary "2 test failures"
                     :test-failures ["FAIL in (test-foo)" "FAIL in (test-bar)"]})

  (def fix-ctx (create-fix-context task pr-info failure-info))
  (:fix/type fix-ctx)  ; => :ci-failure

  ;; Build prompt
  (fix-prompt/build-fix-prompt fix-ctx)

  ;; Parse CI failure
  (triage/parse-ci-failure
   "FAIL in (test-foo)
    expected: 1
    actual: 2")

  ;; Run fix loop (would need generate-fn implementation)
  ;; (run-fix-loop task pr-info failure-info my-generate-fn
  ;;               {:logger logger :worktree-path "/path/to/repo"})

  :leave-this-here)
