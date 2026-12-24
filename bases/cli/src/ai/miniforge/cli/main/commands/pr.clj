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
(ns ai.miniforge.cli.main.commands.pr
  "PR operations using GitHub CLI."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.config.interface :as config-interface]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.commands.pr-monitor :as pr-monitor]
   [ai.miniforge.cli.main.commands.pr-review :as pr-review]
   [ai.miniforge.cli.main.commands.pr-review.rule-source :as rule-source]
   [ai.miniforge.cli.main.commands.scan.options :as options]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner :as workflow-runner]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} working-dir
  "The operator's repo: the URL flow reads its rules here, and fetches the
   PR into a worktree of it."
  []
  (System/getProperty "user.dir"))

;; Shell helpers
(defn- ^{:stratum 0} sh! [& args]
  (apply process/sh args))

;; PR commands
(defn- ^{:stratum 0} print-repo-prs!
  "Print up to 10 PRs of `r` under a header. Returns true when gh listed
   them, false after printing gh's error to stderr."
  [r]
  (println)
  (println (display/style (messages/t :pr/header {:repo r}) :foreground :cyan :bold true))
  (let [result (process/sh "gh" "pr" "list" "--repo" r "--json" "number,title,state,author,createdAt" "--limit" "10")]
    (if (zero? (:exit result))
      (try
        (let [prs (json/parse-string (:out result) true)]
          (if (empty? prs)
            (println (messages/t :pr/no-open))
            (doseq [{:keys [number title state author]} prs]
              (let [status-style (case state
                                   "OPEN" :green
                                   "MERGED" :magenta
                                   "CLOSED" :red
                                   :white)
                    state-badge (display/style
                                 (messages/t :pr/list-state-badge {:state state})
                                 :foreground status-style)]
                (println (messages/t :pr/list-row
                                     {:number      number
                                      :state-badge state-badge
                                      :title       title
                                      :author      (:login author
                                                           (messages/t :pr/list-author-unknown))})))))
          true)
        (catch Exception _
          (let [result2 (process/sh "gh" "pr" "list" "--repo" r "--limit" "10")]
            (if (zero? (:exit result2))
              (do (println (:out result2)) true)
              (do (display/print-error (messages/t :pr/list-failed {:error (:err result2)}))
                  false)))))
      (do (display/print-error (messages/t :pr/query-failed {:error (:err result)}))
          false))))

(defn ^{:stratum 0} pr-merge-cmd
  [opts]
  (let [{:keys [url]} opts]
    (if-not url
      (do
        (display/print-error (messages/t :pr/merge-usage {:command (app-config/command-string "pr merge <pr-url>")}))
        (shared/exit! 1))
      (do
        (display/print-error (messages/t :pr/merge-not-available {:hint (str "gh pr merge " url)}))
        (shared/exit! 1)))))

;; PR Monitor (continuous loop)
(defn ^{:stratum 0} pr-monitor-cmd
  "Delegates to pr-monitor/pr-monitor-cmd, which supports both a fresh
   `--author` start and resuming from the persisted work-list (written by
   the observe phase). See that namespace for full docs."
  [opts]
  (pr-monitor/pr-monitor-cmd opts))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pr-list-cmd
  "List PRs using GitHub CLI. Exits 1 when gh is not on PATH, and when gh
   could not list a repo's PRs (after listing the other repos)."
  [opts load-config-fn]
  (let [{:keys [repo config]} opts
        cfg (load-config-fn config)
        repos (if repo [repo] (get-in cfg [:fleet :repos] []))]

    (cond
      (empty? repos)
      (do
        (display/print-error (messages/t :pr/no-repos))
        (println (messages/t :pr/no-repos-hint {:command (app-config/command-string "fleet add")})))

      (nil? (fs/which "gh"))
      (do
        (display/print-error (messages/t :pr/gh-missing))
        (shared/exit! 1))

      ;; mapv, not every?: one failed repo does not stop the others listing.
      (not (every? true? (mapv print-repo-prs! repos)))
      (shared/exit! 1))))

(defn- ^{:stratum 1} checkout-pr! [pr-number]
  (let [r (sh! "gh" "pr" "checkout" (str pr-number))]
    (when (zero? (:exit r))
      (str/trim (:out (sh! "git" "branch" "--show-current"))))))

(defn- ^{:stratum 1} push! []
  (zero? (:exit (sh! "git" "push"))))

(defn- ^{:stratum 1} gh-pr-head-sha
  "The head commit of `pr-number` via the GitHub CLI, or nil on failure."
  [pr-number]
  (let [r (sh! "gh" "pr" "view" (str pr-number) "--json" "headRefOid" "--jq" ".headRefOid")]
    (when (zero? (:exit r))
      (not-empty (str/trim (:out r))))))

(defn- ^{:stratum 1} gh-pr-cross-repository
  "Whether `pr-number`'s head branch is in another repository than this
   one (a fork's PR), via the GitHub CLI: true, false, or nil when gh fails
   or answers neither. It names the PR the way `checkout-pr!` does, so it
   asks about the PR that would be checked out."
  [pr-number]
  (let [r (sh! "gh" "pr" "view" (str pr-number) "--json" "isCrossRepository" "--jq" ".isCrossRepository")]
    (when (zero? (:exit r))
      (get {"true" true "false" false} (str/trim (:out r))))))

(defn- ^{:stratum 1} gh-pr-base-ref
  "Resolve the base-branch ref for `pr-number` via the GitHub CLI.
   Returns a remote-prefixed ref like \"origin/main\", or nil on failure."
  [pr-number]
  (let [r (sh! "gh" "pr" "view" (str pr-number)
               "--json" "baseRefName" "--jq" ".baseRefName")]
    (when (zero? (:exit r))
      (let [base-name (str/trim (:out r))]
        (when (seq base-name)
          (str "origin/" base-name))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} pr-review-cmd
  "N13 §2.2 Standards Reviewer entry point.

   Fetches the given PR's head into a temporary worktree
   (`pr-lifecycle/with-pr-worktree`, as `pr review-monitor` does), derives
   the base ref, and runs the compliance-scanner there in PR-scoped
   read-only mode. The operator's checkout is not switched, so rule paths,
   the default standards included, resolve against it and not against the
   PR's tree: a PR cannot change the rules it is reviewed against. Prints
   rendered review comments per N13 §2.3 to stdout.

   With `--post`, additionally batch-posts the rendered comments as a
   single PR review (event=COMMENT) via `pr-lifecycle/post-review!`, on
   the worktree's HEAD, the PR head. Does NOT apply fixes — that remains
   the Comment Response Agent's job.

   Pass --repo <path> + --base <ref> to operate on an existing checkout
   without using `gh` to fetch metadata; `--url <pr-url>` is the default
   user-facing flow.

   A `--standards` path that is not a directory, or a `--pack` that cannot
   be found or is not a pack, exits 1 before anything is checked out: none
   of the rules asked for could run. The pack is read only after its links
   are checked (`rule-source/link-refusal`). The review checks both again,
   and refuses rules the operator's checkout changes against the base, as
   when it is on the PR's branch. Any failed review exits 1, with nothing
   posted: a refusal there, a pack file that does not parse, a scan that
   refused a rule, an `--out` format it cannot emit, or, by path, a repo
   that does not exist, a missing `--base`, or a review that threw. So do
   a URL that does not parse, a head or base-ref lookup or a worktree that
   fails, a call with neither a URL nor both `--repo` and `--base`, which
   prints the usage, and, with `--post`, a review that could not be
   posted."
  [opts]
  (let [{:keys [url repo base]} opts
        refusal (or (options/standards-refusal opts)
                    (rule-source/link-refusal (if (and repo base) repo (working-dir))
                                              (some-> (:pack opts) options/pack-source))
                    (options/pack-refusal opts))]
    (cond
      refusal
      (do (display/print-error (:anomaly/message refusal))
          (shared/exit! 1))

      ;; --repo + --base path: operate on existing checkout
      (and repo base)
      (when (anomaly/anomaly? (pr-review/run-pr-review-by-path-cmd opts))
        (shared/exit! 1))

      ;; URL path: parse, checkout, derive base, delegate
      url
      (let [{:keys [number]} (pr-lifecycle/parse-pr-url url)]
        (cond
          (not number)
          (do (display/print-error (messages/t :pr/respond-bad-url))
              (shared/exit! 1))

          :else
          (do
            (display/print-info (messages/t :pr/reviewing {:url url}))
            (let [base-ref (gh-pr-base-ref number)
                  sha      (gh-pr-head-sha number)]
              (cond
                (not sha)
                (do (display/print-error (messages/t :pr/review-head-failed {:n number}))
                    (shared/exit! 1))

                (not base-ref)
                (do (display/print-error (messages/t :pr/review-base-ref-failed))
                    (shared/exit! 1))

                :else
                (let [r (pr-lifecycle/with-pr-worktree
                         (working-dir) number sha
                         (fn [{:keys [worktree-path]}]
                           (pr-review/run-pr-review!
                            worktree-path
                            (cond-> {:base-ref base-ref :rules-repo (working-dir)}
                              (:standards opts) (assoc :standards (:standards opts))
                              (:pack opts)      (assoc :pack (:pack opts))
                              (:rules opts)     (assoc :rules (:rules opts))
                              (:out opts)       (assoc :out (keyword (:out opts)))
                              (:post opts)      (assoc :post? true :pr-number number)))))]
                  (cond
                    (not (dag/ok? r))
                    (do (display/print-error
                         (messages/t :pr/review-worktree-failed
                                     {:n number :code (str (get-in r [:error :code]))
                                      :message (get-in r [:error :message] "")}))
                        (shared/exit! 1))

                    (anomaly/anomaly? (get-in r [:data :result]))
                    (shared/exit! 1))))))))

      :else
      (do (display/print-error
           (messages/t :pr/review-usage
                       {:command (app-config/command-string "pr review <pr-url>")}))
          (shared/exit! 1)))))

(defn ^{:stratum 2} pr-respond-cmd
  "Check out the PR at `url`, fix its review comments in this checkout, and
   push. Runs local only: refused, before anything is checked out, when
   `--execution-mode` or the config asks for governed execution, since the
   governed flow does not push to the PR branch yet. Also refused before
   checkout for a PR whose branch is in another repository, a fork's, or
   when gh cannot tell: the local fix run is not isolated and uses the
   checkout's own content, such as the lint commands its
   `.miniforge/config.edn` declares, which run on this host."
  [opts]
  (let [{:keys [url]} opts
        mode (execution-mode/resolve-mode opts (config-interface/user-config-requires-governed?))]
    (cond
      (not url)
      (display/print-error (messages/t :pr/respond-usage {:command (app-config/command-string "pr respond <pr-url>")}))

      (contains? mode :unknown)
      (do (display/print-error (messages/t :workflow-runner/unknown-execution-mode
                                           {:mode (pr-str (:unknown mode))}))
          (shared/exit! 1))

      (not= {:execution-mode :local} mode)
      (do (display/print-error (messages/t :pr/respond-governed-unsupported))
          (shared/exit! 1))

      :else
      (let [{:keys [number]} (pr-lifecycle/parse-pr-url url)]
        (when-not number
          (display/print-error (messages/t :pr/respond-bad-url))
          (shared/exit! 1))
        (let [cross-repository (gh-pr-cross-repository number)]
          (when-not (false? cross-repository)
            (display/print-error (messages/t (if (nil? cross-repository)
                                               :pr/respond-fork-unknown
                                               :pr/respond-fork-refused)
                                             {:number number}))
            (shared/exit! 1)))
        (display/print-info (messages/t :pr/respond-checkout {:number number}))
        (let [branch (checkout-pr! number)]
          (when-not branch
            (display/print-error (messages/t :pr/respond-checkout-failed))
            (shared/exit! 1))
          (display/print-info (messages/t :pr/respond-on-branch {:branch branch}))
          (let [cwd (System/getProperty "user.dir")
                result (pr-lifecycle/respond-to-comments!
                        url cwd
                        (fn [spec run-opts]
                          (workflow-runner/run-workflow-from-spec! spec (merge {:quiet true} run-opts)))
                        push!
                        opts)]
            (if (anomaly/anomaly? result)
              (do
                (display/print-error (:anomaly/message result))
                (shared/exit! 1))
              (display/print-info
               (messages/t :pr/respond-done
                           {:comments (:comments-found result)
                            :files    (:files-processed result)
                            :fixed    (count (filter :succeeded? (:fixes result)))
                            :pushed   (if (:pushed? result)
                                        (messages/t :pr/respond-pushed)
                                        "")})))))))))
