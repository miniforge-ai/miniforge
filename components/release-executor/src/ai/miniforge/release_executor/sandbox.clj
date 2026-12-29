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
(ns ai.miniforge.release-executor.sandbox
  "Sandbox operations for release executor.

   Mirrors the git.clj API but routes commands through the DAG executor's
   Docker backend. Used when the workflow runs in sandbox mode, where the
   container serves as an isolated workspace for file I/O, git ops, and PR creation.

   All commands are governed — they execute inside the task capsule via
   dag/executor-execute!, never through host-side shell/sh.

   The single commands these operations are built from (`exec!`, the path
   and branch-name guards, output parsing, one-command git and gh calls)
   live in `sandbox.commands`. Aliases keep the names callers use here.
   This namespace calls `commands` directly, so redefining `sandbox/exec!`
   steers only callers outside it; redefine `commands/exec!` to steer the
   operations here too."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.release-executor.sandbox.commands :as commands]
   [ai.miniforge.release-executor.timeouts-config :as timeouts-config]
   [ai.miniforge.redaction.interface :as redaction]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Aliases: the moved definitions keep their sandbox names for callers.
(def ^{:stratum 0} exec!
  "Alias of `commands/exec!`."
  commands/exec!)

(def ^{:stratum 0} validate-safe-branch-name
  "Alias of `commands/validate-safe-branch-name`."
  commands/validate-safe-branch-name)

(def ^{:stratum 0} check-gh-auth!
  "Alias of `commands/check-gh-auth!`."
  commands/check-gh-auth!)

(def ^{:stratum 0} detect-default-branch
  "Alias of `commands/detect-default-branch`."
  commands/detect-default-branch)

(def ^{:stratum 0} commit-changes!
  "Alias of `commands/commit-changes!`."
  commands/commit-changes!)

(def ^{:stratum 0} edit-pr-body!
  "Alias of `commands/edit-pr-body!`."
  commands/edit-pr-body!)

(def ^{:stratum 0} diff-stats
  "Alias of `commands/diff-stats`."
  commands/diff-stats)

(def ^{:stratum 0} count-test-defs
  "Alias of `commands/count-test-defs`."
  commands/count-test-defs)

(defn ^{:stratum 0} remote-branch-sha!
  "The commit origin's `branch` points at, via `git ls-remote` in the
   sandbox: {:success? true :sha sha-or-nil} (nil: no such branch), or the
   failed command's result. The ls-remote asks the executor for git
   credentials, since origin in the capsule holds none; the local
   `remote get-url` checks do not. Only the exact ref is read
   (`dag/ls-remote-sha`), so a decoy such as
   refs/heads/x/refs/heads/`branch` cannot stand in for it. Refused, with
   nothing read from origin, while origin has no configured URL, config
   sets a remote group named origin, or a push URL holds a `%`
   (`commands/origin-target-failure`): a push would not go where
   ls-remote asks, or to one repository the release can name. The two
   `git remote get-url` reads go through the same `commands/config-reader`
   as that check."
  [executor env-id branch exec-opts]
  (let [read (commands/config-reader executor env-id exec-opts)]
    (or (commands/validate-safe-branch-name branch)
        (commands/origin-target-failure read)
        (let [fetch  (read ["git" "remote" "get-url" "origin"])
              pushes (read push-auth/push-url-argv)]
        ;; ls-remote asks origin's fetch URL; it speaks for the push only
        ;; when the push goes there and nowhere else.
          (if-not (and (result/succeeded? fetch) (result/succeeded? pushes)
                       (= [(str/trim (:output fetch))]
                          (remove str/blank? (str/split-lines (:output pushes)))))
            (result/shell-failure (msg/t :push/probe-destination-differs))
            (let [r (commands/exec! executor env-id ["git" "ls-remote" "origin" (str "refs/heads/" branch)]
                                    (assoc exec-opts :git-credentials? true))]
              (if (result/succeeded? r)
                (result/shell-success {:sha (dag/ls-remote-sha (str/trim (:output r "")) branch)})
                r)))))))

(defn ^{:stratum 0} stage-files!
  "Stage files in the sandbox container. Returns a shell failure result if
   any path is unsafe (see validate-safe-container-path) — an unvalidated
   path containing a single quote or other shell metacharacter would
   otherwise break out of the single-quoting below, since exec! routes
   string commands through `sh -c`. An empty/nil `file-paths` short-circuits
   to a no-op success without shelling out at all — relying on git's own
   no-args behavior for `git add` (currently a harmless advisory exit 0,
   but unstated and not something to depend on) would also leak that
   advisory message into :output."
  [executor env-id file-paths]
  (cond
    (= file-paths :all)
    (commands/exec! executor env-id "git add .")

    (empty? file-paths)
    (result/shell-success {:output ""})

    :else
    (if-let [invalid (some commands/validate-safe-container-path file-paths)]
      invalid
      (commands/exec! executor env-id
                      (str "git add " (str/join " " (map #(str "'" % "'") file-paths)))))))

(defn ^{:stratum 0} try-checkout-branch
  "Try to checkout a new branch off the current HEAD. When the name already
   exists and the branch contains HEAD, check it out instead: a retried or
   resumed release of the same run, whose branch name is fixed, carries on
   with the branch it made rather than a renamed one (which would get a
   second PR). Fails when the existing branch does not contain HEAD.

   Branches off HEAD (not `origin/<base-branch>`) so the new branch
   inherits whatever commits the task worktree already carries — e.g.
   the per-phase boundary commits the workflow runtime makes after
   plan/implement/verify/review. If we branched off `origin/<base>`
   instead, those commits would be discarded and a downstream
   `git add .` would find nothing to stage. `:base-branch` is still
   tracked for the PR-creation step, which uses it as the merge base."
  [executor env-id branch-name base-branch]
  (if-let [guard (commands/validate-safe-branch-name branch-name)]
    guard
    (let [checkout-r (commands/exec! executor env-id
                                     (str "git checkout -b " branch-name))]
      (if (result/succeeded? checkout-r)
        (result/shell-success {:branch branch-name :base-branch base-branch})
        (let [exists?  (result/succeeded?
                        (commands/exec! executor env-id ["git" "rev-parse" "--verify" "--quiet"
                                                         (str "refs/heads/" branch-name)]))
              holds?   (and exists?
                            (result/succeeded?
                             (commands/exec! executor env-id ["git" "merge-base" "--is-ancestor"
                                                              "HEAD" branch-name])))
              checkout (when holds? (commands/exec! executor env-id ["git" "checkout" branch-name]))]
          (cond
            (not exists?) (result/shell-failure (str "Failed to create branch: " (:error checkout-r))
                                                {:branch nil})
            (not holds?)  (result/shell-failure (msg/t :branch/diverged {:branch branch-name})
                                                {:branch nil})
            (result/succeeded? checkout)
            (result/shell-success {:branch branch-name :base-branch base-branch :reused? true})
            :else (result/shell-failure (str "Failed to check out branch: " (:error checkout))
                                        {:branch nil})))))))

(defn ^{:stratum 0} fetch-branch!
  "Fetch origin/<branch> into the sandbox. `create-branch!` fetches only the
   detected default; when a stacked-PR base is a parent task's branch, this
   pulls it so later `origin/<base>` range diffs / commits-ahead and the PR
   merge-base resolve instead of failing on a missing remote-tracking ref.
   Returns a shell-result."
  [executor env-id branch]
  (or (commands/validate-safe-branch-name branch)
      (commands/exec! executor env-id (str "git fetch origin " branch) {:git-credentials? true})))

(defn ^{:stratum 0} commits-ahead-of-base
  "Count commits HEAD has added since branching from `origin/<base>`.
   Counts against the merge-base (`origin/<base>...HEAD`, three-dot
   form, right-only) so concurrent movement of `origin/<base>` while
   the workflow was running doesn't artificially shrink the count to
   zero. Returns nil on git failure (caller treats nil as 'unknown',
   not zero). Used by step-stage-dirty-files to recognise that a clean
   worktree may still carry unreleased work in the form of boundary
   commits — when the implementer's writes were committed at the
   implement-phase boundary, the release branch inherits them and
   there is nothing left to stage."
  [executor env-id base-branch]
  (when-not (commands/validate-safe-branch-name base-branch)
    (let [r (commands/exec! executor env-id
                            (str "git rev-list --count --right-only origin/" base-branch "...HEAD"))]
      (when (result/succeeded? r)
        (try
          (Long/parseLong (str/trim (:output r "0")))
          (catch NumberFormatException _ nil))))))

(defn ^{:stratum 0} write-file!
  "Write content to a file inside the sandbox container.
   Uses base64 encoding to safely transfer arbitrary content.
   Returns a shell failure result if `path` is unsafe."
  [executor env-id path content]
  (if-let [invalid (commands/validate-safe-container-path path)]
    invalid
    (let [encoded (.encodeToString (java.util.Base64/getEncoder)
                                   (.getBytes content "UTF-8"))
          cmd (str "mkdir -p \"$(dirname '" path "')\" && "
                   "echo '" encoded "' | base64 -d > '" path "'")]
      (commands/exec! executor env-id cmd))))

(defn ^{:stratum 0} push-branch!
  "Push branch to origin inside the sandbox container, submodules left
   alone (`push-auth/no-submodules-arg`), with the full refspec
   refs/heads/<branch>:refs/heads/<branch>, so remote.origin.push cannot
   map it to another ref; `-u` sets the branch's upstream to that ref.
   The push runs as an argv, not through a shell.
   Optional opts supports :env for credential injection.
   If the push fails and opts carry GH_TOKEN, retries once with the token in
   that push's environment (`token-auth-env`), which also covers an SSH
   origin; origin and .git/config are never modified. Refused, with
   nothing pushed, while origin has no configured URL, config sets a
   remote group named origin, or a push URL holds a `%`
   (`commands/origin-target-failure`). The retry runs only after a check
   of its own, a new `commands/config-reader` that also reads origin's
   URL for its environment, allows it."
  ([executor env-id branch-name] (push-branch! executor env-id branch-name {}))
  ([executor env-id branch-name opts]
   (or (commands/validate-safe-branch-name branch-name)
       (commands/origin-target-failure (commands/config-reader executor env-id opts))
       (let [push   ["git" "push" "-u" push-auth/no-submodules-arg "origin"
                     (str "refs/heads/" branch-name ":refs/heads/" branch-name)]
             result (commands/exec! executor env-id push opts)]
         ;; A push stopped mid-way may have reached origin: retrying it over
         ;; HTTPS would hide that unknown outcome behind the retry's.
         (if (or (result/succeeded? result) (:timed-out? result) (:interrupted? result))
           result
           (if-let [token (get-in opts [:env "GH_TOKEN"])]
             (let [read (commands/config-reader executor env-id opts)]
               (or (commands/origin-target-failure read)
                   (let [url-r      (read ["git" "remote" "get-url" "origin"])
                         remote-url (when (result/succeeded? url-r) (str/trim (get url-r :output "")))]
                     (if-let [auth-env (commands/token-auth-env remote-url token)]
                       (commands/exec! executor env-id push (update opts :env merge auth-env))
                       result))))
             result))))))

(defn ^{:stratum 0} force-push!
  "Push BRANCH to origin inside the sandbox with `--force-with-lease`,
   submodules left alone (`push-auth/no-submodules-arg`), asking the
   executor for git credentials. The command names origin and the full
   refspec refs/heads/<branch>:refs/heads/<branch>, so neither
   branch.<name>.pushRemote, remote.pushDefault nor push.default picks
   where it goes, and remote.origin.push cannot remap it. It runs as an
   argv, not through a shell. Refused, with
   nothing pushed, as `push-branch!` is (`commands/origin-target-failure`).
   OPTS are the exec opts of the release's gh commands."
  [executor env-id branch opts]
  (or (commands/validate-safe-branch-name branch)
      (commands/origin-target-failure (commands/config-reader executor env-id opts))
      (commands/exec! executor env-id
                      ["git" "push" "--force-with-lease" push-auth/no-submodules-arg "origin"
                       (str "refs/heads/" branch ":refs/heads/" branch)]
                      (assoc opts :git-credentials? true))))

(defn ^{:stratum 0} pr-base!
  "The base branch of the PR at `pr-url`, via `gh pr view` in the
   sandbox against `repository` (`pr-lookup/pinned-argv`):
   {:success? true :base name}, or the failed command's result.
   Optional exec-opts supports :env for GH_TOKEN. The read stops at its
   :timeout-ms, or at `:release-executor/default-timeout-ms` when that is
   not positive."
  [executor env-id pr-url repository exec-opts]
  (let [limit (get timeouts-config/timeouts :release-executor/default-timeout-ms)
        r     (commands/exec! executor env-id (pr-lookup/pinned-argv (pr-lookup/base-argv pr-url) repository)
                              (update exec-opts :timeout-ms #(if (and % (pos? %)) % limit)))]
    (if (result/succeeded? r)
      (result/shell-success {:base (:output r)})
      r)))

(defn- ^{:stratum 0} look-up-head
  "pr-lookup/head-from-lookups for `head-branch`, else for the branch
   checked out in the sandbox. The git reads take `exec-opts` without its
   :env, so they run where gh will run and without the token. Each reads
   config, which a FIFO can hold with no end, so it stops at the deadline
   for a config listing, or at a shorter :timeout-ms the caller sets."
  [executor env-id head-branch exec-opts]
  (let [opts (commands/config-read-opts exec-opts)]
    (pr-lookup/head-from-lookups (if head-branch
                                   (result/shell-success {:output head-branch})
                                   (commands/exec! executor env-id pr-lookup/branch-argv opts))
                                 (commands/exec! executor env-id pr-lookup/push-url-argv opts))))

(defn ^{:stratum 0} diff-stats-range
  "Get diff stats for the changes this branch introduced since branching
   from `origin/<base>` — i.e. `git diff origin/<base>...HEAD` with the
   three-dot form, which compares HEAD to the merge-base rather than to
   the current tip of `origin/<base>`. The two-dot form would compare
   trees directly, so files merged into `origin/<base>` while the
   workflow was running would surface as spurious deletions on the
   branch and trip the destructive-diff gate. Mirrors `diff-stats` but
   reads the merge-base range rather than the staged index. Used in
   the boundary-commits release path."
  [executor env-id base-branch]
  (when-not (commands/validate-safe-branch-name base-branch)
    (let [r (commands/exec! executor env-id
                            (str "git diff origin/" base-branch "...HEAD --numstat"))]
      (when (result/succeeded? r)
        (commands/numstat-totals (:output r ""))))))

(defn ^{:stratum 0} count-test-defs-range
  "Count deftest forms added/removed in `origin/<base>...HEAD` (three-dot,
   merge-base diff). Mirrors `count-test-defs` but reads the merge-base
   range so the destructive-diff gate keeps inspecting the commits this
   branch introduced — not deltas caused by `origin/<base>` moving
   forward concurrently."
  [executor env-id base-branch]
  (when-not (commands/validate-safe-branch-name base-branch)
    (let [r (commands/exec! executor env-id
                            (str "git diff origin/" base-branch "...HEAD -U0"))]
      (when (result/succeeded? r)
        (commands/count-deftest (:output r ""))))))

(defn ^{:stratum 0} reuse-open-pr!
  "The open PR from `head-branch` in `repository`, the head's, into `base`,
   via gh in the sandbox against `pr-repository` (`pr-lookup/open-argv`,
   `pr-lookup/pinned-argv`), for a `gh pr create` that found one: a
   release retry reuses it rather than opening a duplicate. A failure
   carrying the lookup's error, or saying it lists none, when it does not
   find one; with no `head-branch` (a detached HEAD), gh does not run."
  [executor env-id {:keys [head-branch base repository pr-repository] :as named} exec-opts]
  (let [r   (when head-branch
              (commands/exec! executor env-id
                              (pr-lookup/pinned-argv (pr-lookup/open-argv head-branch base) pr-repository)
                              exec-opts))
        url (when (result/succeeded? r) (pr-lookup/open-url repository (:output r)))]
    (if-let [pr (some-> url commands/parse-pr-ref)]
      (result/shell-success pr)
      (result/shell-failure (msg/t :pr/named-unresolved
                                   (assoc named :error (or (not-empty (:error r))
                                                           (msg/t :pr/named-not-listed named))))
                            {:pr-url nil :pr-number nil}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} find-pr!
  "Look up the PR `branch` already has into `base`, in any state, via gh in
   the sandbox against `repository` (`pr-lookup/pinned-argv`; see
   pr-lookup). Only a PR from the repository origin pushes to counts
   (`look-up-head`): another fork's PR from a branch of the same name is
   not this release's. Optional exec-opts supports :env for GH_TOKEN.
   Returns {:success? true :pr pr-or-nil}, or the failed command's result.
   A stopped lookup of the head is that result, and gh does not run."
  [executor env-id branch base repository exec-opts]
  (or (commands/validate-safe-branch-name branch)
      (let [{:keys [stopped] head-repository :repository} (look-up-head executor env-id branch exec-opts)]
        (or stopped
            (let [r (commands/exec! executor env-id (pr-lookup/pinned-argv (pr-lookup/lookup-argv branch base) repository)
                                    exec-opts)]
              (if (result/succeeded? r)
                (result/shell-success {:pr (pr-lookup/parse-lookup head-repository (:output r))})
                r))))))

(defn ^{:stratum 1} create-pr!
  "Create a pull request using gh CLI inside the sandbox container.
   Optional exec-opts supports :env for GH_TOKEN injection.
   Returns {:success? bool :pr-number int :pr-url string :error string}.

   Two robustness guarantees beyond the bare gh call:
   - A `gh pr create` that exits 0 but prints no PR URL is a FAILURE, not a
     phantom success — release must never ship a PR doc claiming a PR it
     never opened.
   - A branch that already has an open PR (retry/resume) reuses that PR
     rather than opening a duplicate: the open PR from the head's
     repository into `base` (`pr-lookup/open-argv`). An open PR into
     another base is not reused, and the creation fails.

   gh runs against :repository (`pr-lookup/pinned-argv`).

   The head is the branch checked out in the sandbox, named as origin's
   (`pr-lookup/head-ref`) and passed as `--head`: gh's own head detection
   can miss a pushed branch when the checkout has a second remote for the
   same repository. A detached HEAD leaves the head to gh. An interrupted
   or timed-out lookup, or an unsafe branch name, returns a failure
   without running gh.

   Title and body are LLM-written and may quote a credential the agent saw;
   secrets in them are replaced with the redaction marker before gh runs."
  ([executor env-id pr-opts] (create-pr! executor env-id pr-opts {}))
  ([executor env-id {:keys [title body base-branch repository]} exec-opts]
   (let [base (or base-branch "main")]
     (or (commands/validate-safe-branch-name base)
         (let [{:keys [stopped branch head] head-repository :repository} (look-up-head executor env-id nil exec-opts)]
           (or stopped
               (some-> branch commands/validate-safe-branch-name)
               (let [argv (pr-lookup/create-argv (redaction/redact title) (redaction/redact body) base head)
                     r    (commands/exec! executor env-id (pr-lookup/pinned-argv argv repository) exec-opts)]
                 (cond
                   (result/succeeded? r)
                   (if-let [pr (commands/parse-pr-ref (:output r ""))]
                     (result/shell-success pr)
                     (result/shell-failure (msg/t :pr/create-unconfirmed
                                                  {:output (str/trim (:output r ""))})
                                           {:pr-url nil :pr-number nil}))

                   (commands/pr-already-exists? (:error r))
                   (reuse-open-pr! executor env-id {:head-branch branch :head (or head branch) :base base
                                                    :repository head-repository :pr-repository repository}
                                   exec-opts)

                   :else
                   (result/shell-failure (:error r) (merge {:pr-url nil :pr-number nil}
                                                           (select-keys r [:timed-out? :interrupted?])))))))))))

(defn ^{:stratum 1} create-branch!
  "Create a new git branch inside the sandbox container, off the current
   HEAD (so phase-boundary commits already on the task branch carry
   forward). Fetches `origin/<default-branch>` first so the PR-creation
   step has a fresh merge base to compare against. `default-branch` is
   validated with `validate-safe-branch-name` and the fetch is issued as
   an argv vector (never a shell string) — the same guard and pattern
   already used elsewhere in this file — even though it's normally
   derived from git's own symbolic-ref output, not directly attacker
   controlled.

   Returns {:success? bool :branch string :base-branch string :error string}"
  [executor env-id branch-name]
  (let [default-branch (commands/detect-default-branch executor env-id)]
    (if-let [invalid (commands/validate-safe-branch-name default-branch)]
      invalid
      (let [fetch-r (commands/exec! executor env-id ["git" "fetch" "origin" default-branch]
                                    {:git-credentials? true})]
        (if-not (result/succeeded? fetch-r)
          (result/shell-failure (str "Failed to fetch: " (:error fetch-r)) {:branch nil})
          (try-checkout-branch executor env-id branch-name default-branch))))))
