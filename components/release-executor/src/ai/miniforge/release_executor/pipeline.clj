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
(ns ai.miniforge.release-executor.pipeline
  "The release pipelines and the PR steps they end with:
   `execute-release-phase` and `publish-release`, `step-create-pr` and
   `step-update-pr-body`. Moved from `release-executor.core` unchanged, so
   neither file is over the stratum layer budget; core keeps the pipeline
   state, the steps before the PR and `prepare-release`."
  (:require
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.release-executor.core :as core]
   [ai.miniforge.release-executor.effects :as effects]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [ai.miniforge.release-executor.timeouts-config :as timeouts-config]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} url-names-repository?
  "True when PR-URL, https://<host>/<owner>/<repo>/pull/<n>, is a PR in
   REPOSITORY, `<host>/<owner>/<repo>` (`push-auth/url-repository`),
   ignoring case as GitHub does."
  [repository pr-url]
  (let [named (some-> (re-matches #"(https://[^/]+/[^/]+/[^/]+)/pull/\d+/?" (str pr-url))
                      second
                      push-auth/url-repository)]
    (boolean (and named (.equalsIgnoreCase ^String named (str repository))))))

(defn ^{:stratum 0} with-provenance
  "Prepend the provenance frontmatter to a PR body. Idempotent: a body that
   already opens with a `---` frontmatter block is returned unchanged."
  [body state]
  (let [body (str body)]
    (if (str/starts-with? body "---\n")
      body
      (str (core/provenance-frontmatter state) body))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} step-create-pr
  "Create the pull request, unless the branch already has one.  Dispatches
   git backend based on :host-mode?.

   Looks the branch's PR into the release's base up first, in any state,
   so a stacked release into a parent branch does not take the branch's PR
   into another base: an open PR is reused (a
   retried or resumed release), and so is a merged one whose head is this
   release's commit. A merged PR of another commit, or a closed PR, fails
   the release rather than opening another or reporting work no PR holds;
   a failed lookup fails it too, since creating blind could duplicate.
   git/create-pr! and sandbox/create-pr! also reuse a PR that gh reports
   as already existing. Every gh command here, on the host and in the
   sandbox, runs against :pr-repository (`pr-lookup/pinned-argv`), and a
   PR the lookup lists outside it fails the release as
   :pr-repository-differs, as a recorded one does.

   With a run id, opening the PR is an effect transaction keyed on the run
   and the branch (see effects). A creation an earlier attempt left
   mid-effect is settled by a lookup into every base
   (`pr-lookup/any-base`). A listed PR into another base counts only when
   GitHub created it at or after the record's dispatch, less
   `:release-executor/pr-created-margin-ms` (`pr-lookup/this-creation?`,
   which compares this host's clock with GitHub's); any other leaves the
   creation pending. A PR that counts is judged as a recorded one below,
   its base read back, so one GitHub retargeted fails the release rather
   than being opened again; none means it never opened and it is opened
   now. A PR the record names
   outside :pr-repository, origin's repository, fails the release as
   :pr-repository-differs instead of being reused, on the host, where its
   number names another PR in the repository gh runs against, and in the
   sandbox; a release with no :pr-repository fails as
   :pr-repository-unknown. Either way gh is not asked about the PR. A PR
   the record names is reused only when its base, read back with `gh pr view`
   (`git/pr-base!`, `sandbox/pr-base!`), is the release's base
   (`pr-lookup/default-base` when it names none). Another base, as when
   GitHub retargeted the PR after its parent merged, or a base gh cannot
   read, fails the release as :pr-unconfirmed. A PR opened now whose URL
   names another repository than :pr-repository fails the same way as a
   recorded one, before any step edits it; its creation stays recorded. (GitHub keeps one open
   PR per head branch, and create-pr! reuses it on \"already exists\", so
   a lookup that lags a real creation cannot produce a second PR.)"
  [state]
  (cond
    (core/failed? state)           state
    (not (:create-pr? state)) state
    :else
    (let [{:keys [release-meta base-branch host-mode? worktree-path
                  executor environment-id branch commit-sha]} state
          lookup   (fn [base]
                     (if host-mode?
                       (git/find-pr! worktree-path branch base (core/host-token state) (:pr-repository state))
                       (sandbox/find-pr! executor environment-id branch base (:pr-repository state)
                                         (core/gh-exec-opts state))))
          found    (lookup base-branch)
          existing (:pr found)
          key      (core/effect-key state effects/pr-create-class branch)
          dir      (effects/store-dir (:context state))
          pr-observed (fn [pr] (cond-> {:pr/number (:pr-number pr) :pr/url (:pr-url pr)}
                                 (:pr-state pr) (assoc :pr/state (:pr-state pr)
                                                       :pr/head-sha (:pr-head-sha pr))))
          ;; A listed PR this release must not claim: closed, or merged at
          ;; another commit. Applied to every PR a lookup lists.
          refusal  (fn [pr]
                     (cond
                       (= "CLOSED" (:pr-state pr))
                       (core/fail state :pr-closed (msg/t :pr/closed {:branch branch :pr-url (:pr-url pr)}))
                       (and (= "MERGED" (:pr-state pr)) (not= commit-sha (:pr-head-sha pr)))
                       (core/fail state :pr-merged (msg/t :pr/merged-other {:branch branch
                                                                            :pr-url (:pr-url pr)}))))
          ;; A PR an earlier attempt recorded, or gh reports opening (OPENED?),
          ;; outside origin's repository, or with no repository to judge it
          ;; by. Checked before gh reads it.
          elsewhere (fn [pr & [opened?]]
                      (let [repository (:pr-repository state)]
                        (cond
                          (nil? repository)
                          (core/fail state :pr-repository-unknown
                                     (msg/t (if opened? :pr/opened-repository-unknown :pr/recorded-repository-unknown)
                                            {:branch branch :pr-url (:pr-url pr)}))

                          (not (url-names-repository? repository (:pr-url pr)))
                          (core/fail state :pr-repository-differs
                                     (msg/t (if opened? :pr/opened-elsewhere :pr/recorded-elsewhere)
                                            {:branch branch :pr-url (:pr-url pr) :repository repository})))))
          intended (or base-branch pr-lookup/default-base)
          ;; A recorded PR into another base than the release's: GitHub
          ;; retargets a child PR when its parent merges, and the record may
          ;; come from a release into another base. The lookup above lists
          ;; only PRs into the release's base, so it does not see them.
          other-base (fn [pr]
                       (let [r (if host-mode?
                                 (git/pr-base! worktree-path (:pr-url pr) (core/host-token state)
                                               (:pr-repository state))
                                 (sandbox/pr-base! executor environment-id (:pr-url pr) (:pr-repository state)
                                                   (core/gh-exec-opts state)))]
                         (cond
                           (not (result/succeeded? r))
                           (core/fail state :pr-unconfirmed
                                      (msg/t :pr/recorded-base-unread {:branch branch :pr-url (:pr-url pr)
                                                                       :error  (:error r)}))
                           (not= intended (:base r))
                           (core/fail state :pr-unconfirmed
                                      (msg/t :pr/recorded-other-base {:branch   branch :pr-url (:pr-url pr)
                                                                      :base     (pr-str (:base r))
                                                                      :intended (pr-str intended)})))))
          reuse    (fn [pr] (assoc state
                                   :pr-number  (:pr-number pr)
                                   :pr-url     (:pr-url pr)
                                   :pr-reused? true
                                   :pr-merged? (= "MERGED" (:pr-state pr))))
          refused  (when existing (or (elsewhere existing) (refusal existing)))]
      (cond
        (not (result/succeeded? found))
        (core/fail state :pr-lookup-failed (msg/t :pr/lookup-failed {:branch branch
                                                                     :error  (:error found)}))

        refused refused

        existing
        (do (when key
              (effects/settle-pending! dir key (constantly {:effect/observed (pr-observed existing)
                                                            :effect/matched? true})))
            (reuse existing))

        :else
        (let [pr-opts {:title       (:release/pr-title release-meta)
                       :body        (with-provenance (:release/pr-body release-meta) state)
                       :base-branch base-branch}
              create  #(if host-mode?
                         (git/create-pr! worktree-path (assoc pr-opts :repository (:pr-repository state))
                                         (core/host-token state))
                         (sandbox/create-pr! executor environment-id
                                             (assoc pr-opts :repository (:pr-repository state))
                                             (core/gh-exec-opts state)))
              {:keys [outcome observed failure detail ran?]}
              (if key
                (effects/transact!
                 dir key {:branch branch :base base-branch}
                 #(let [r (create)] (core/effect-report r (pr-observed r)))
                 ;; Into every base: GitHub may have retargeted a PR the
                 ;; earlier attempt opened, which the base-filtered lookup
                 ;; would miss and the creation would then repeat.
                 ;; A PR into another base counts only when GitHub created it
                 ;; after this record entered :committing, its
                 ;; :effect/updated-at (`pr-lookup/this-creation?`): an older
                 ;; PR from the same branch leaves the creation pending.
                 (fn [record]
                   (let [f  (lookup pr-lookup/any-base)
                         pr (:pr f)]
                     (when (result/succeeded? f)
                       (cond
                         (nil? pr) {:effect/observed nil :effect/matched? false}
                         (pr-lookup/this-creation? pr intended (:effect/updated-at record)
                                                   (get timeouts-config/timeouts
                                                        :release-executor/pr-created-margin-ms))
                         {:effect/observed (pr-observed pr) :effect/matched? true})))))
                (let [r (create)]
                  (if (result/succeeded? r)
                    {:outcome :done :observed (pr-observed r) :ran? true}
                    {:outcome :failed :failure (:error r)})))]
          (cond
            ;; Opened now. The URL comes from gh's output, which in the
            ;; sandbox is the capsule's gh: judged like a recorded PR's
            ;; before the body step edits that number. The effect stays
            ;; recorded, so a retry fails the same way rather than creating.
            (and (= :done outcome) ran?)
            (or (elsewhere {:pr-url (:pr/url observed)} true)
                (assoc state :pr-number (:pr/number observed) :pr-url (:pr/url observed)))

            ;; Opened by an earlier attempt whose record (or the reconciling
            ;; lookup) names the PR: the lookup above can lag. Judged like
            ;; any listed PR.
            (and (= :done outcome) (:pr/url observed))
            (let [pr {:pr-number (:pr/number observed) :pr-url (:pr/url observed)
                      :pr-state (:pr/state observed) :pr-head-sha (:pr/head-sha observed)}]
              (or (elsewhere pr) (refusal pr) (other-base pr) (reuse pr)))

            ;; Recorded as opened, yet nothing names the PR: do not claim it.
            (= :done outcome)
            (core/fail state :pr-unconfirmed (msg/t :pr/recorded-not-found {:branch branch}))

            (= :failed outcome)
            (core/fail state :pr-create-failed failure)

            :else
            (core/fail state :pr-unresolved (msg/t :pr/unresolved {:branch branch
                                                                   :detail (pr-str detail)}))))))))

(defn ^{:stratum 1} step-update-pr-body
  "Update the GitHub PR body when the initial body was missing or degraded.
   Dispatches git backend based on :host-mode?."
  [state]
  (cond
    (core/failed? state)                               state
    (not (:create-pr? state))                     state
    (not (:pr-number state))                      state
    (not (core/pr-body-needs-update? (:release-meta state))) state
    (:pr-merged? state)                           state
    :else
    (let [{:keys [release-meta pr-number host-mode? worktree-path
                  executor environment-id logger
                  code-artifacts workflow-data]} state
          body (with-provenance
                 (core/render-pr-body-fallback release-meta code-artifacts workflow-data)
                 state)]
      (try
        (if host-mode?
          (git/edit-pr-body! worktree-path pr-number body (core/host-token state) (:pr-repository state))
          (sandbox/edit-pr-body! executor environment-id pr-number body (:pr-repository state)
                                 (core/gh-exec-opts state)))
        (when logger
          (log/info logger :release-executor :pr-body-updated
                    {:data {:pr-number pr-number
                            :reason    :degraded-agent-body
                            :source    :fallback-renderer}}))
        state
        (catch Exception e
          (when logger
            (log/warn logger :release-executor :pr-body-update-failed
                      {:message (.getMessage e)}))
          state)))))

;------------------------------------------------------------------------------ Layer 2

;; Main execute function
(defn ^{:stratum 2} execute-release-phase
  "Execute the release phase: prepare-release's steps, then
   publish-release's, with no gate between them.

   Accepts two backends transparently:

   - **Sandbox mode**: `:executor` + `:environment-id` in context; all git/gh
     ops route through the DAG executor (governed-mode capsule).

   - **Host mode**: `:worktree-path` in context, no `:executor` / `:environment-id`;
     git/gh ops run directly on the host (local-dogfood path).

   Arguments:
   - workflow-state - Workflow state with :workflow/artifacts
   - context        - Execution context with :worktree-path, :executor,
                      :environment-id, :github-token, :logger, etc.
   - opts           - Options with :releaser (optional), :release-meta (optional)

   Returns:
   {:success? bool
    :artifacts [release-artifact]
    :errors []
    :metrics {...}}"
  [workflow-state context opts]
  (let [logger        (:logger context)
        initial-state (core/release-state workflow-state context opts)]

    (when logger
      (log/info logger :release-executor :phase-started
                {:data {:worktree-path (:worktree-path initial-state)
                        :create-pr?    (:create-pr? initial-state)}}))

    (-> initial-state
        core/step-validate-inputs
        core/step-scope-github-token
        core/step-check-gh-auth
        core/step-generate-metadata
        core/step-create-branch
        core/step-stage-dirty-files
        core/step-validate-diff
        core/step-commit
        core/step-push
        step-create-pr
        core/step-generate-pr-doc
        step-update-pr-body
        core/step-build-artifact
        core/step-save-artifact
        core/pipeline->result)))

(defn ^{:stratum 2} publish-release
  "Second half of the release: push the branch prepare-release made, open
   the PR (when :create-pr?), and build and save the release artifact.
   `prepared` is a prepare-release result's :prepared; `context` is as for
   execute-release-phase. Returns a result as execute-release-phase."
  [prepared context]
  (-> (merge (core/release-state {} context {}) prepared)
      core/step-validate-inputs
      core/step-scope-github-token
      core/step-verify-prepared
      core/step-push
      step-create-pr
      core/step-generate-pr-doc
      step-update-pr-body
      core/step-build-artifact
      core/step-save-artifact
      core/pipeline->result))
