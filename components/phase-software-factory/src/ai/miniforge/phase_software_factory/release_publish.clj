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
(ns ai.miniforge.phase-software-factory.release-publish
  "The release phase's publish half: push the branch enter-release
   prepared and open its PR, from leave-release, after the gates ran.

   Split out of `release` (rule 210)."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.phase.interface.gate :as phase-gate]
            [ai.miniforge.phase-software-factory.messages :as messages]
            [ai.miniforge.release-executor.interface :as release-executor]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workspace.interface :as workspace]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} resolve-github-token
  "The GitHub token for capsule PR operations, from the first source that
   gives a value other than nil (false included, which is then refused):
   the execution options' (passed by the task runner), the context's,
   else `config/resolve-token`'s, the chain the capsule's git credentials
   use: MINIFORGE_GIT_TOKEN, the profile's GitHub token, GH_TOKEN, then
   `gh auth token` on the host, which gives up after 10 s.

   Returns a non-blank string, nil when no source gives one, or an
   anomaly: the one `config/resolve-token` returned, or a
   :release/invalid-token one naming the source of a token that is not a
   non-blank string, or holds a NUL or a line break, which no process
   environment takes. Its text never includes the value."
  [ctx]
  (when-let [[source token] (if-some [token (get-in ctx [:execution/opts :github-token])]
                              [:execution/opts token]
                              (if-some [token (get-in ctx [:execution/github-token])]
                                [:execution/github-token token]
                                (when-some [token (config/resolve-token :github)]
                                  [:config/resolve-token token])))]
    (if (or (anomaly/anomaly? token)
            (and (string? token) (not (str/blank? token)) (not (re-find #"[\x00\r\n]" token))))
      token
      (anomaly/anomaly :invalid-input
                       (messages/t :release/invalid-token {:source source})
                       {:type :release/invalid-token :token/source source}))))

(defn ^{:stratum 0} token-refused
  "The failure of a release whose GitHub token is ANOMALY
   (`resolve-github-token`), logged. It carries the anomaly. enter-release
   returns it before preparing, and `publish-prepared` before pushing."
  [anomaly logger]
  (let [type (get-in anomaly [:anomaly/data :type] :release/token-unresolved)]
    (log/error logger :release :release/token-refused {:data {:type type}})
    (response/failure (:anomaly/message anomaly) {:data {:type type :anomaly anomaly}})))

(defn- ^{:stratum 0} pr-missing
  "The failure of a publish asked to open a PR that reported none,
   logged."
  [logger]
  (log/error logger :release :release/pr-missing {})
  (response/failure (messages/t :release/pr-missing) {:data {:type :release/pr-missing}}))

(defn- ^{:stratum 0} create-pr-option
  "Whether the release opens a PR: an explicit value in the execution
   options (false included), else the phase config's, else true."
  [ctx config]
  (let [opt (get-in ctx [:execution/opts :create-pr?])]
    (if (some? opt) opt (get config :create-pr? true))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish-prepared
  "Publish what enter-release prepared through `publish-context`, folding
   the outcome into the phase `result`: on success its output gains the
   release artifacts, the publish metrics and :workflow/pr-info. A failure
   keeps the prepared output (readiness, consultation) beside the error. A
   result with no :release/prepared fails rather than completing without a
   push, and so does one whose :github-token is an anomaly
   (`token-refused`): nothing is pushed."
  [result publish-context logger]
  (let [failed   (fn [failure]
                   (cond-> failure
                     (:output result) (assoc :output (:output result))))
        prepared (get-in result [:output :release/prepared])
        token    (:github-token publish-context)]
    (cond
      (not prepared)
      (failed (response/failure (messages/t :release/not-prepared)
                                {:data {:type :release/not-prepared}}))

      (anomaly/anomaly? token)
      (failed (token-refused token logger))

      :else
      (try
        (let [exec-result (release-executor/publish-release prepared publish-context)]
          (cond
            ;; PR creation was asked for: a release with no PR is not done.
            (and (:success? exec-result) (:create-pr? publish-context)
                 (not (get-in exec-result [:artifacts 0 :artifact/content :pr-url])))
            (failed (pr-missing logger))

            (:success? exec-result)
            (let [content (:artifact/content (first (:artifacts exec-result)))]
              (update result :output
                      (fn [output]
                        (cond-> (assoc output
                                       :release/status    :completed
                                       :release/artifacts (:artifacts exec-result)
                                       :release/metrics   (merge (:release/metrics output)
                                                                 (:metrics exec-result)))
                          (:pr-url content)
                          (assoc :workflow/pr-info {:pr-number  (:pr-number content)
                                                    :pr-url     (:pr-url content)
                                                    :branch     (:branch content)
                                                    :commit-sha (:commit-sha content)})))))

            :else
            (do (log/error logger :release :release/publish-failed
                           {:data {:errors (:errors exec-result)}})
                (failed (response/failure (messages/t :release/publish-failed)
                                          {:data {:errors  (:errors exec-result)
                                                  :metrics (:metrics exec-result)}})))))
        (catch Exception e
          (log/error logger :release :release/publish-threw {:message (ex-message e)})
          (failed (response/failure e)))))))

(defn ^{:stratum 1} build-publish-context
  "Build the release executor context from phase context: where the
   branch lives, how to reach it, and the PR settings. Includes
   :github-token so the release executor can inject GH_TOKEN into the
   capsule's environment for gh CLI authentication.

   The phase-local `logger` is threaded in so the release executor's
   log calls (phase-started / fail / phase-completed) are emitted
   even when the workflow ctx lacks :execution/logger — observed in
   the 2026-05-03 dogfood, where release failed in 0ms with zero
   visible log lines because the executor's logger was nil."
  [ctx config logger]
  {;; Preserve the original precedence — explicit ctx worktree paths
   ;; win over config; the blessed resolver is the LAST resort,
   ;; adding the opts key + the governed-fail / CWD decision (no
   ;; silent user.dir downgrade) in place of the old bare fallback.
   :worktree-path (or (get-in ctx [:execution/worktree-path])
                      (get-in ctx [:worktree-path])
                      (get-in config [:worktree-path])
                      (workspace/resolve-execution-workdir ctx "release"))
   :executor (get-in ctx [:execution/executor])
   :environment-id (get-in ctx [:execution/environment-id])
   :logger (or (get-in ctx [:execution/logger]) logger)
   :artifact-store (get-in ctx [:execution/artifact-store])
   :event-stream (:event-stream ctx)
   ;; Allow disabling PR creation via config or execution opts. An explicit
   ;; false in opts wins (an `or` read it as absent).
   :create-pr? (create-pr-option ctx config)
   ;; PR base override for a dependency-chained DAG task: the DAG
   ;; orchestrator passes the parent task's branch so this task's PR
   ;; STACKS on the parent (base = parent branch) instead of opening
   ;; against the default branch with a cumulative diff. Absent (root
   ;; tasks / non-DAG runs) → executor falls back to the default branch.
   :base-branch (get-in ctx [:execution/opts :release/base-branch])
   ;; PR provenance → rendered as YAML frontmatter on the PR body so
   ;; a PR maps deterministically back to its workflow run + spec.
   ;; :workflow is the PARENT run id for a DAG sub-task (shared across
   ;; the run's PRs) else this run's id; :task distinguishes DAG tasks.
   ;; :origin is the run's lineage (the parent's for a DAG task), the same
   ;; across resume attempts; the release branch is keyed on it. A DAG
   ;; task restored from a checkpoint written before lineage was recorded
   ;; has only :workflow/parent-id, which keyed its branch then.
   :provenance {:workflow (or (get-in ctx [:execution/input :workflow/parent-id])
                              (get-in ctx [:execution/id]))
                :origin   (or (get-in ctx [:execution/input :workflow/origin-id])
                              (get-in ctx [:execution/input :workflow/parent-id])
                              (get-in ctx [:execution/origin-id])
                              (get-in ctx [:execution/id]))
                :spec     (get-in ctx [:execution/input :spec/path])
                :task     (get-in ctx [:execution/input :task/id])}
   ;; Resolve and inject GitHub token for capsule gh CLI auth. Only a
   ;; release that opens a PR uses it: one with none neither pushes nor
   ;; runs gh, so a bad credential does not fail it.
   :github-token (when (create-pr-option ctx config) (resolve-github-token ctx))})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish-when-allowed
  "Publish (push and PR) what enter-release prepared, when the prepare
   succeeded, did not skip, and no gate failed; otherwise return `ctx`
   unchanged. Called by leave-release before it records the outcome."
  [ctx]
  (let [result   (get-in ctx [:phase :result])
        publish? (and (phase/result-succeeded? result)
                      (not (get-in result [:output :skipped]))
                      (not= :release/zero-files (get-in result [:error :data :type]))
                      (not (phase-gate/gate-failed? (:phase ctx))))]
    (if-not publish?
      ctx
      (let [logger    (or (get-in ctx [:execution/logger])
                          (log/create-logger {:min-level :debug :output :human}))
            config    (phase/merge-with-defaults (get ctx :phase-config))
            published (publish-prepared result (build-publish-context ctx config logger) logger)]
        ;; Single derived projection of the canonical pr-info onto ctx-level
        ;; :workflow/pr-info, which several consumers still read directly
        ;; (runner_events completion event, CLI summary, evidence-bundle) until
        ;; they migrate to response/release-pr-info. The projected value is
        ;; derived from the authority via that accessor ({:result result} is the
        ;; phase-result shape it expects), so this copy can never hold a value
        ;; the authority doesn't — a derived cache of one reader, not a second
        ;; source of truth.
        (cond-> (assoc-in ctx [:phase :result] published)
          (phase/result-succeeded? published)
          (assoc :workflow/pr-info (response/release-pr-info {:result published})))))))
