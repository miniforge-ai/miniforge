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
(ns ai.miniforge.pr-lifecycle.interface
  "Public API for the PR lifecycle component.

   Provides automated PR lifecycle management including:
   - Branch/PR creation
   - CI status monitoring
   - Review monitoring
   - Comment triage (actionable vs non-actionable)
   - Comment classification (change-request/question/bot/noise)
   - PR monitor loop (autonomous comment resolution)
   - Automated fix generation for CI failures and review feedback
   - Merge policy enforcement
   - Per-PR budget enforcement

   The PR lifecycle controller drives tasks from implementation
   through merge with minimal manual intervention. The PR monitor
   loop autonomously resolves reviewer comments after release."
  (:require
   [ai.miniforge.pr-lifecycle.controller :as controller]
   [ai.miniforge.pr-lifecycle.ci-monitor :as ci]
   [ai.miniforge.pr-lifecycle.ci-checks :as ci-checks]
   [ai.miniforge.pr-lifecycle.classifier :as classifier]
   [ai.miniforge.pr-lifecycle.review-monitor :as review]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.fix-prompt :as fix-prompt]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.pr-lifecycle.github :as github]
   [ai.miniforge.pr-lifecycle.github-conversation :as conversation]
   [ai.miniforge.pr-lifecycle.listener-registry :as listener-registry]
   [ai.miniforge.pr-lifecycle.policy-eval-responder :as policy-eval-responder]
   [ai.miniforge.pr-lifecycle.policy-eval.fs :as policy-fs]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.pr-lifecycle.resume-dispatcher :as resume-dispatcher]
   [ai.miniforge.pr-lifecycle.review-scheduler :as review-scheduler]
   [ai.miniforge.pr-lifecycle.triage :as triage]
   [ai.miniforge.pr-lifecycle.merge :as merge]
   [ai.miniforge.pr-lifecycle.events :as events]
   [ai.miniforge.pr-lifecycle.monitor-config :as mconfig]
   [ai.miniforge.pr-lifecycle.monitor-events :as mevents]
   [ai.miniforge.pr-lifecycle.monitor-loop :as monitor]
   [ai.miniforge.pr-lifecycle.monitor-budget :as mbudget]
   [ai.miniforge.pr-lifecycle.monitor-worklist :as mworklist]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.pr-lifecycle.responder :as responder]
   [ai.miniforge.pr-lifecycle.responder-fix :as responder-fix]))

;------------------------------------------------------------------------------ Layer 0

;; Events
(def ^{:stratum 0} event-types
  "Valid PR lifecycle event types.
   :pr/opened :pr/ci-passed :pr/ci-failed :pr/review-approved
   :pr/review-changes-requested :pr/comment-actionable :pr/merged
   :pr/closed :pr/rebase-needed :pr/conflict :pr/fix-pushed"
  events/event-types)

(def ^{:stratum 0} create-event-bus
  "Create an event bus for publishing and subscribing to PR events.

   Example:
     (def bus (create-event-bus))
     (subscribe! bus :my-handler (fn [e] (println e)))"
  events/create-event-bus)

(def ^{:stratum 0} publish!
  "Publish an event to the event bus."
  events/publish!)

(def ^{:stratum 0} subscribe!
  "Subscribe to events on the event bus.

   Example:
     (subscribe! bus :ci-events
                 (fn [e] (handle-ci-event e))
                 (fn [e] (#{:pr/ci-passed :pr/ci-failed} (:event/type e))))"
  events/subscribe!)

(def ^{:stratum 0} unsubscribe!
  "Unsubscribe from events."
  events/unsubscribe!)

(def ^{:stratum 0} events-for-task
  "Get all events for a specific task."
  events/events-for-task)

(def ^{:stratum 0} events-for-pr
  "Get all events for a specific PR."
  events/events-for-pr)

;; Event constructors
(def ^{:stratum 0} pr-opened
  "Build a `:pr/opened` event map.
   Args: [dag-id run-id task-id pr-id pr-url branch sha].
   Returns an event map with `:event/id` `:event/type :pr/opened`
   `:event/timestamp` plus `:dag/id :run/id :task/id :pr/id :pr/url
   :pr/branch :pr/sha`. Pure constructor — never throws."
  events/pr-opened)

(def ^{:stratum 0} ci-passed
  "Build a `:pr/ci-passed` event map.
   Args: [dag-id run-id task-id pr-id sha]. Returns an event map with
   `:event/type :pr/ci-passed` plus `:dag/id :run/id :task/id :pr/id
   :pr/sha`. Pure constructor."
  events/ci-passed)

(def ^{:stratum 0} ci-failed
  "Build a `:pr/ci-failed` event map.
   Args: [dag-id run-id task-id pr-id sha logs]. Returns an event map
   with `:event/type :pr/ci-failed` plus `:dag/id :run/id :task/id
   :pr/id :pr/sha :ci/logs`. Pure constructor."
  events/ci-failed)

(def ^{:stratum 0} review-approved
  "Build a `:pr/review-approved` event map.
   Args: [dag-id run-id task-id pr-id approvers]. Returns an event map
   with `:event/type :pr/review-approved` plus `:dag/id :run/id
   :task/id :pr/id :review/approvers`. Pure constructor."
  events/review-approved)

(def ^{:stratum 0} review-changes-requested
  "Build a `:pr/review-changes-requested` event map.
   Args: [dag-id run-id task-id pr-id comments]. Returns an event map
   with `:event/type :pr/review-changes-requested` plus `:dag/id
   :run/id :task/id :pr/id :review/comments`. Pure constructor."
  events/review-changes-requested)

(def ^{:stratum 0} comment-actionable
  "Build a `:pr/comment-actionable` event map.
   Args: [dag-id run-id task-id pr-id comment-data]. Returns an event
   map with `:event/type :pr/comment-actionable` plus `:dag/id :run/id
   :task/id :pr/id :comment`. Pure constructor."
  events/comment-actionable)

(def ^{:stratum 0} merged
  "Build a `:pr/merged` event map.
   Arities: [dag-id run-id task-id pr-id merge-sha] (labels default to
   an empty set) and [... merge-sha labels] where `labels` is a
   coll of GitHub label-name strings, coerced to a set. Returns an
   event map with `:event/type :pr/merged` plus `:dag/id :run/id
   :task/id :pr/id :pr/merge-sha :pr/labels`. Pure constructor."
  events/merged)

(def ^{:stratum 0} rebase-needed
  "Build a `:pr/rebase-needed` event map.
   Args: [dag-id run-id task-id pr-id base-sha]. Returns an event map
   with `:event/type :pr/rebase-needed` plus `:dag/id :run/id :task/id
   :pr/id :pr/base-sha`. Pure constructor."
  events/rebase-needed)

(def ^{:stratum 0} fix-pushed
  "Build a `:pr/fix-pushed` event map.
   Args: [dag-id run-id task-id pr-id sha fix-type] where `fix-type`
   is one of `:ci-fix` `:review-fix` `:conflict-fix`. Returns an event
   map with `:event/type :pr/fix-pushed` plus `:dag/id :run/id
   :task/id :pr/id :pr/sha :fix/type`. Pure constructor."
  events/fix-pushed)

;; Comment triage
(def ^{:stratum 0} classify-comment
  "Classify a comment as actionable or non-actionable.

   Arguments:
   - comment: Comment string or map with :body :author :path :line

   Options:
   - :threshold - Actionable score threshold (default 1)
   - :author-whitelist - Authors whose comments are always actionable

   Returns {:actionable? bool :reason keyword :scores {...}}

   Example:
     (classify-comment \"Please fix the null pointer exception\")
     ; => {:actionable? true :reason :actionable-indicators ...}"
  triage/classify-comment)

(def ^{:stratum 0} triage-comments
  "Triage a collection of comments.

   Options:
   - :policy - :actionable-only (default) :all :none
   - :threshold - Actionable score threshold
   - :author-whitelist - Authors whose comments are always actionable

   Returns {:actionable [...] :non-actionable [...] :stats {...}}

   Example:
     (triage-comments [\"LGTM\" \"Please add tests\"])"
  triage/triage-comments)

(def ^{:stratum 0} parse-ci-failure
  "Parse CI failure logs into structured actionable items.

   Returns {:test-failures [...] :lint-errors [...] :build-errors [...]
            :actionable-summary string}"
  triage/parse-ci-failure)

(def ^{:stratum 0} extract-failing-files
  "Extract file paths mentioned in CI failures."
  triage/extract-failing-files)

(def ^{:stratum 0} extract-requested-changes
  "Extract specific requested changes from review comments."
  triage/extract-requested-changes)

(def ^{:stratum 0} group-changes-by-file
  "Group requested changes by file for efficient processing."
  triage/group-changes-by-file)

;; CI monitoring
(def ^{:stratum 0} create-ci-monitor
  "Create a CI monitor for a PR.

   Options:
   - :poll-interval-ms - Polling interval (default 30000)
   - :timeout-ms - Total timeout (default 3600000 = 1 hour)
   - :event-bus - Event bus for publishing events

   Example:
     (def monitor (create-ci-monitor dag-id run-id task-id 123 \"/path/to/repo\"))"
  ci/create-ci-monitor)

(def ^{:stratum 0} poll-ci-status
  "Poll CI status once.
   Returns {:status keyword :checks [...] :event event-or-nil}"
  ci/poll-ci-status)

(def ^{:stratum 0} run-ci-monitor
  "Run the CI monitor until checks complete or timeout.

   Options:
   - :on-poll - Callback after each poll
   - :on-complete - Callback when complete

   Returns final status map."
  ci/run-ci-monitor)

(def ^{:stratum 0} stop-ci-monitor
  "Stop a running CI monitor."
  ci/stop-ci-monitor)

(def ^{:stratum 0} compute-ci-status
  "Compute overall CI status from individual checks.
   Returns {:status keyword :passed [] :failed [] :pending []}"
  ci-checks/compute-ci-status)

;; Review monitoring
(def ^{:stratum 0} create-review-monitor
  "Create a review monitor for a PR.

   Options:
   - :poll-interval-ms - Polling interval (default 30000)
   - :required-approvals - Number of required approvals (default 1)
   - :event-bus - Event bus for publishing events
   - :triage-policy - Comment triage policy (default :actionable-only)

   Example:
     (def monitor (create-review-monitor dag-id run-id task-id 123 \"/path/to/repo\"
                                         :required-approvals 2))"
  review/create-review-monitor)

(def ^{:stratum 0} poll-review-status
  "Poll review status once.
   Returns {:status keyword :reviews {...} :new-comments [...] :events [...]}"
  review/poll-review-status)

(def ^{:stratum 0} run-review-monitor
  "Run the review monitor.

   Options:
   - :on-poll - Callback after each poll
   - :stop-on-status - Set of statuses that stop monitoring (default #{:approved})

   Returns final status map."
  review/run-review-monitor)

(def ^{:stratum 0} stop-review-monitor
  "Stop a running review monitor."
  review/stop-review-monitor)

(def ^{:stratum 0} compute-review-status
  "Compute overall review status from reviews.
   Returns {:status keyword :approvers [...] :changes-requested-by [...]}"
  review/compute-review-status)

;; GitHub conversation management
(def ^{:stratum 0} get-thread-id
  "Get GraphQL thread ID from a comment ID.

   GitHub review comments have both a REST API comment ID and a
   GraphQL thread ID. This function fetches the thread ID needed
   for resolving conversations.

   Arguments:
   - worktree-path: Path to git worktree
   - comment-id: REST API comment ID (integer)

   Returns DAG result with :thread-id or error

   Example:
     (get-thread-id \"/path/to/repo\" 2780310737)
     ; => {:success true :data {:thread-id \"PRRT_...\" :is-resolved false}}"
  github/get-thread-id)

(def ^{:stratum 0} reply-to-comment
  "Post a reply to a review comment thread.

   Arguments:
   - worktree-path: Path to git worktree
   - pr-number: Pull request number
   - comment-id: Comment ID to reply to
   - message: Reply message text

   Returns DAG result with reply info or error

   Example:
     (reply-to-comment \"/path/to/repo\" 148 2780310737 \"Fixed in PR #150\")
     ; => {:success true :data {:reply-id ... :url \"https://...\"}}"
  github/reply-to-comment)

(def ^{:stratum 0} resolve-conversation
  "Mark a conversation thread as resolved via GraphQL.

   Arguments:
   - worktree-path: Path to git worktree
   - thread-id: GraphQL thread ID (starts with 'PRRT_' or 'RT_')

   Returns DAG result with resolution status or error

   Example:
     (resolve-conversation \"/path/to/repo\" \"PRRT_kwDO...\")
     ; => {:success true :data {:thread-id \"PRRT_...\" :resolved true}}"
  github/resolve-conversation)

(def ^{:stratum 0} reply-and-resolve
  "Reply to a review comment and resolve its conversation thread.

   Arguments:
   - worktree-path: Path to git worktree
   - pr-number: PR number (where the comment was made)
   - comment-id: Review comment ID to reply to
   - message: Reply text
   - logger: Optional logger instance

   Options:
   - :auto-resolve - Whether to resolve the thread (default true)

   Returns DAG result with :reply-posted, :resolved and :reply-url;
   a failed resolution keeps the reply's success.

   Example:
     (reply-and-resolve \"/path/to/repo\" 148 2780310737 \"Fixed in commit abc123.\" logger)
     ; => {:success true :data {:reply-posted true :resolved true :thread-id \"PRRT_...\"}}"
  conversation/reply-and-resolve)

(def ^{:stratum 0} git-head-sha
  "Return the full HEAD SHA of `worktree-path`, or nil. Convenience
   helper for callers of `post-review!` that need a `commit-id` after
   a `gh pr checkout`."
  github/git-head-sha)

(def ^{:stratum 0} post-review!
  "Post a single PR review batching multiple inline comments
   (N13 §2.2 Standards Reviewer end-cap).

   Bundles N violations into one review via the create-a-review REST
   endpoint so the PR shows a single expandable review instead of N
   top-level comments. Posted with `event: \"COMMENT\"` (non-blocking
   — no approval / changes-requested semantics). The `{owner}/{repo}`
   API template is resolved by `gh` from the worktree's git remote.

   Arguments:
   - worktree-path: path to a checkout of the PR's repo
   - pr-number:     pull request number
   - commit-id:     full SHA of the PR's head commit. REQUIRED — the
                    create-review API returns 422 on inline
                    `comments[]` payloads without it. Use
                    `git-head-sha` after a `gh pr checkout`.
   - body:          review summary string (markdown)
   - comments:      vector of comment records — accepts either the
                    `compliance-scanner.comments` shape
                    (`:comment/path`/`:comment/line`/`:comment/body`)
                    or a flatter `{:path :line :body}` shape.

   Returns DAG result with `{:review-id :url :state :comment-count}`
   on success or typed error on failure.

   Example:
     (let [sha (git-head-sha \"/path/to/repo\")]
       (post-review! \"/path/to/repo\" 808 sha \"Standards review (3 findings)\"
                     [{:comment/path \"src/foo.clj\"
                       :comment/line 42
                       :comment/body \"...payload edn block...\"}]))
     ; => {:ok? true :data {:review-id ... :url \"https://...\" ...}}"
  github/post-review!)

(def ^{:stratum 0} review-marker
  "Invisible HTML comment appended to every review body posted via
   `post-review!`. Lets `existing-review-shas` recognize prior posts
   authored by the N13 Standards Reviewer."
  github/review-marker)

;; Review scheduling (N13 §2.2 auto-trigger)
(def ^{:stratum 0} existing-review-shas
  "Return `(dag/ok #{sha …})` of head SHAs for which we've already
   posted a marker-bearing standards review on `pr-number`.
   Pages through `gh api .../reviews --paginate`."
  review-scheduler/existing-review-shas)

(def ^{:stratum 0} pr-needs-review?
  "Pure predicate: true when `pr` (a `:pr/sha`-bearing map from
   `pr-poller/poll-open-prs`) has no entry in `existing-shas`."
  review-scheduler/pr-needs-review?)

(def ^{:stratum 0} partition-needs-review
  "Split a vector of `pr-poller`-shaped PR maps into
   `{:needs-review [...] :already-reviewed [...]}` against the
   `existing-shas-by-pr` map (keyed by `:pr/number`)."
  review-scheduler/partition-needs-review)

(def ^{:stratum 0} with-pr-worktree
  "Bracketing helper: fetch PR head, create an ephemeral detached
   worktree at `sha` under `/tmp/mf-review-<sha>`, invoke `f` with
   `{:worktree-path string :sha string}`, then clean up. Returns
   `(dag/ok {:result <f-return> :sha <sha>})` on success or the
   failing DAG result on setup failure."
  review-scheduler/with-pr-worktree)

(def ^{:stratum 0} fetch-pr-head!
  "Fetch the PR head into `refs/miniforge-review/pr-<n>`. DAG result."
  review-scheduler/fetch-pr-head!)

;; Listener registry (N13 §2.7)
(def ^{:stratum 0} listener-registry-default-storage-path
  "Default on-disk path for the listener registry artifact, relative
   to the worktree root."
  listener-registry/default-storage-path)

(def ^{:stratum 0} listener-registry-default-ttl-seconds
  "Default `:ttl-seconds` per spec §Lifecycle (7 days)."
  listener-registry/default-ttl-seconds)

(def ^{:stratum 0} register-listener!
  "Persist a new listener entry per N13 §2.7. Required `params` keys:
   `:pr/url :pr/repo-id :pr/number :agent/id :runtime :resume-channel
   :registered-by`. Returns DAG result `(dag/ok {:listener-id <uuid>
   :path <storage-path>})` on success.

   Registration is rejected when `:registered-by` isn't one of the
   three canonical moments (`:authoring-agent` / `:operator` /
   `:workflow`) per spec §Registration moments."
  listener-registry/register!)

(def ^{:stratum 0} unregister-listener!
  "Transition `listener-id` (under `pr-url`) to `:cancelled`. Returns
   `(dag/err :listener-registry/listener-not-found ...)` if no such
   entry exists."
  listener-registry/unregister!)

(def ^{:stratum 0} mark-listener-dispatched!
  "Transition `listener-id` to `:dispatched`, recording
   `:resume/dispatched-at` and `:resume/dispatch-id`. Called by the
   Resume Signal Dispatcher (separate component) on a successful
   primer delivery."
  listener-registry/mark-dispatched!)

(def ^{:stratum 0} cancel-listeners-on-pr-close!
  "Transition every `:active` listener for `pr-url` to `:cancelled`.
   Called when `pull_request.closed` arrives with `merged: false`."
  listener-registry/mark-cancelled-on-pr-close!)

(def ^{:stratum 0} sweep-expired-listeners!
  "Transition every `:active` entry whose TTL has elapsed to
   `:expired`. Idempotent."
  listener-registry/sweep-expired!)

(def ^{:stratum 0} read-listener-registry
  "Load the registry from `worktree-path`'s `.miniforge/listener-registry.edn`.
   Returns `(dag/ok <registry>)` (empty registry on missing file) or
   typed error on parse failure."
  listener-registry/read-registry)

(def ^{:stratum 0} listeners-for-pr
  "Pure: return all entries (any status) for `pr-url`."
  listener-registry/entries-for-pr)

(def ^{:stratum 0} active-listeners-for-pr
  "Pure: return entries with `:status :active` for `pr-url`."
  listener-registry/active-entries-for-pr)

(def ^{:stratum 0} listeners-for-agent
  "Pure: return all entries (any status) bound to `agent-id` across
   all PRs."
  listener-registry/entries-for-agent)

;; Resume Signal Dispatcher (N13 §2.7 §Dispatch)
(def ^{:stratum 0} resume-dispatcher-supported-channel-kinds
  "Channel kinds with a real handler in v0 (`#{:webhook}`)."
  resume-dispatcher/supported-channel-kinds)

(def ^{:stratum 0} build-resume-primer
  "Pure: build the N13 §2.7 resume primer from a merged-PR record
   + a single listener entry. See `resume-dispatcher/build-primer`."
  resume-dispatcher/build-primer)

(def ^{:stratum 0} channel-supported?
  "Pure predicate: true when the listener's channel kind has a real
   handler in v0."
  resume-dispatcher/channel-supported?)

(def ^{:stratum 0} dispatch-resume-listener!
  "Build primer + dispatch via the listener's channel + mark
   `:dispatched` on success. Returns DAG result. Channel-side
   failures decorate `:error :data` with `:listener/id` for
   correlation."
  resume-dispatcher/dispatch-listener!)

(def ^{:stratum 0} dispatch-pr-merge!
  "Walk every `:active` listener for `pr-url` and dispatch each.
   Returns `{:pr-url :listener-count :dispatched [...] :failed [...]}`.
   Per-listener failures don't abort — they're collected."
  resume-dispatcher/dispatch-pr-merge!)

;; Comment Response Agent — policy-eval path (N13 §2.5)
(def ^{:stratum 0} policy-eval-author
  "GitHub login the N13 Standards Reviewer posts under
   (`miniforge-policy-evaluator[bot]`)."
  policy-eval-responder/policy-eval-author)

(def ^{:stratum 0} policy-eval-comment?
  "True when `comment` was posted by the N13 Standards Reviewer."
  policy-eval-responder/policy-eval-comment?)

(def ^{:stratum 0} classify-policy-eval-fix
  "Pure: decide what to do with one policy-eval comment. Returns
   `{:action :apply | :escalate | :skip :reason ... :payload ...}`."
  policy-eval-responder/classify-fix)

(def ^{:stratum 0} plan-policy-eval-fixes
  "Pure: partition a vector of comments into
   `{:to-apply [...] :to-escalate [...] :to-skip [...]}`."
  policy-eval-responder/plan-fixes)

(def ^{:stratum 0} respond-to-policy-comments!
  "Top-level entry: filter to policy-eval comments, plan, apply
   single-line `:violation/suggested-fix` patches in-place, commit
   + push, reply + resolve on each fixed thread.

   Multi-line / non-fixable comments escalate via the result's
   `:escalated` vector — operator (or future Comment Response
   Agent's LLM dispatch) handles those.

   Returns DAG result with the full per-pass summary."
  policy-eval-responder/respond-to-policy-comments!)

;; Worktree path guards (shared with fix-loop/apply-fix-to-worktree)
(def ^{:stratum 0} safe-worktree-path
  "Resolve `relative-path` under `worktree-root` for a read or write.
   Returns the canonical path, or nil when it escapes the worktree or
   reaches git metadata: the git dir, common dir or hooks dir git reports,
   a `.git` component, or an untracked file a symlink in that metadata
   points at. Refuses every path when git cannot report its metadata.
   Args: [worktree-root relative-path]."
  policy-fs/safe-worktree-path)

(def ^{:stratum 0} safe-worktree-entry-path
  "Like `safe-worktree-path` for a delete: checks the directory entry
   `relative-path` names without following a final symlink. Returns its
   absolute path or nil. Args: [worktree-root relative-path]."
  policy-fs/safe-worktree-entry-path)

(def ^{:stratum 0} hooks-disabled-git-args
  "Global git options that stop every hook from running, the fsmonitor
   hook included. The fix loop puts them before each git command it
   issues after writing generated files; other writers of agent output
   can do the same."
  git-dir/hooks-disabled-args)

(def ^{:stratum 0} hooks-disabled-git-env
  "`hooks-disabled-git-args` as environment variables (GIT_CONFIG_COUNT,
   GIT_CONFIG_KEY_n, GIT_CONFIG_VALUE_n), for git commands a caller does
   not build itself, such as the implementer's file collection."
  git-dir/hooks-disabled-env)

(def ^{:stratum 0} approve-fix-config!
  "The operator's approval of a fix worktree as it is now: record its git
   configuration as the one fixes may run with, and clear its quarantine.
   Args: [worktree-path]. Returns {:keys [config key names, subsections
   shown as *] :cleared quarantine-record-or-nil}, or an anomaly."
  fix-trust/approve!)

;; Fix loop
(def ^{:stratum 0} create-fix-context
  "Build context pack for fix generation.

   Arguments:
   - task: Task definition with acceptance criteria
   - pr-info: PR information
   - failure-info: CI/review failure information

   Options:
   - :current-diff - Current PR diff
   - :dependency-artifacts - Artifacts from completed dependencies
   - :previous-fixes - Previous fix attempts"
  fix/create-fix-context)

(def ^{:stratum 0} build-fix-prompt
  "Build a prompt for the fix agent based on failure type."
  fix-prompt/build-fix-prompt)

(def ^{:stratum 0} generate-fix
  "Generate a fix using the inner loop.
   Returns {:success? bool :artifact patch-artifact :metrics {...}}"
  fix/generate-fix)

(def ^{:stratum 0} run-fix-loop
  "Run the complete fix loop for a failure.

   Options:
   - :worktree-path - Path to git worktree (required)
   - :max-attempts - Max fix attempts (default 3)
   - :event-bus - Event bus for publishing events

   Returns {:success? bool :commit-sha string :reply-posted? bool
            :attempts int :metrics {...}}"
  fix/run-fix-loop)

(def ^{:stratum 0} fix-ci-failure
  "Convenience function for fixing CI failures."
  fix/fix-ci-failure)

(def ^{:stratum 0} fix-review-feedback
  "Convenience function for fixing review feedback."
  fix/fix-review-feedback)

(def ^{:stratum 0} fix-merge-conflict
  "Convenience function for fixing merge conflicts."
  fix/fix-merge-conflict)

;; Merge
(def ^{:stratum 0} default-merge-policy
  "Default merge policy configuration."
  merge/default-merge-policy)

(def ^{:stratum 0} merge-methods
  "Supported merge methods: :merge :squash :rebase"
  merge/merge-methods)

(def ^{:stratum 0} evaluate-merge-readiness
  "Evaluate if a PR is ready to merge according to policy.
   Returns {:ready? bool :checks {...} :blocking [...]}

   Example:
     (evaluate-merge-readiness \"/path/to/repo\" 123 default-merge-policy)"
  merge/evaluate-merge-readiness)

(def ^{:stratum 0} rebase-pr!
  "Rebase a PR onto the latest base branch."
  merge/rebase-pr!)

(def ^{:stratum 0} attempt-merge
  "Attempt to merge a PR, handling common failure cases.
   Context :expected-head-sha pins external evidence to the merge candidate.
   Returns result with merge status and events."
  merge/attempt-merge)

;; Controller (full lifecycle orchestration)
(def ^{:stratum 0} create-controller
  "Create a PR lifecycle controller for a task.

   Arguments:
   - dag-id: DAG run ID
   - run-id: Run instance ID
   - task-id: Task ID
   - task: Task definition

   Options:
   - :worktree-path - Path to git worktree (required)
   - :event-bus - Event bus for publishing events
   - :logger - Logger instance
   - :generate-fn - Agent generation function
   - :merge-policy - Merge policy map
   - :max-fix-iterations - Max fix iterations (default 5)

   Example:
     (def ctrl (create-controller dag-id run-id task-id task
                                  :worktree-path \"/path/to/repo\"
                                  :generate-fn my-generator))"
  controller/create-controller)

(def ^{:stratum 0} create-pr!
  "Create a PR for the task.
   Returns result with PR info."
  controller/create-pr!)

(def ^{:stratum 0} start-ci-monitoring!
  "Start CI monitoring for the PR."
  controller/start-ci-monitoring!)

(def ^{:stratum 0} start-review-monitoring!
  "Start review monitoring for the PR."
  controller/start-review-monitoring!)

(def ^{:stratum 0} handle-ci-failure!
  "Handle a CI failure by running the fix loop."
  controller/handle-ci-failure!)

(def ^{:stratum 0} handle-review-feedback!
  "Handle review feedback by running the fix loop."
  controller/handle-review-feedback!)

(def ^{:stratum 0} attempt-merge!
  "Attempt to merge the PR."
  controller/attempt-merge!)

(def ^{:stratum 0} run-lifecycle!
  "Run the full PR lifecycle for a task.

   This is the main entry point that orchestrates:
   1. PR creation
   2. CI monitoring
   3. Review monitoring
   4. Fix loops for failures
   5. Merge

   Arguments:
   - controller: Controller state atom
   - code-artifact: Initial code artifact

   Options:
   - :skip-pr-creation? - Skip PR creation if PR exists
   - :on-event - Callback for lifecycle events

   Returns final status map.

   Example:
     (run-lifecycle! controller code-artifact
                     :on-event #(println \"Event:\" %))"
  controller/run-lifecycle!)

;; Comment classification (category-based, complements triage)
(def ^{:stratum 0} categorize-comment
  "Classify a comment into a category: :change-request :question :approval
   :bot-comment :untrusted :noise. Humans without an OWNER, MEMBER or
   COLLABORATOR author association (and not in :trusted-authors) are
   :untrusted and never acted on.

   Arguments:
   - comment: Map with :body, :author, :author-association, :id, :path, :line keys

   Options:
   - :generate-fn — LLM generation function for ambiguous comments
   - :self-author — Author login to filter self-comments (loop prevention)
   - :trusted-authors — Logins acted on regardless of author association

   Returns {:category keyword :confidence keyword :method keyword :comment map}

   Example:
     (categorize-comment {:body \"Please fix the null pointer\" :author \"alice\"
                          :author-association \"MEMBER\"})
     ; => {:category :change-request :confidence :medium :method :heuristic ...}"
  classifier/classify-comment)

(def ^{:stratum 0} categorize-comments
  "Classify a batch of comments into categories.

   Returns {:change-requests [...] :questions [...] :approvals [...]
            :bot-comments [...] :untrusted [...] :noise [...] :all [...]
            :stats {...}}

   Example:
     (categorize-comments [{:body \"Add tests\" :author \"alice\"
                            :author-association \"MEMBER\"}
                           {:body \"LGTM!\" :author \"bob\"
                            :author-association \"OWNER\"}]
                          :self-author \"miniforge[bot]\")"
  classifier/classify-comments)

;; PR Poller (GitHub adapter)
(def ^{:stratum 0} poll-open-prs
  "Poll GitHub for open PRs authored by a given login.
   Returns DAG result with :prs vector of PR info maps."
  poller/poll-open-prs)

(def ^{:stratum 0} current-github-login
  "Resolve the authenticated GitHub login (default :self-author for PR
   monitoring), or nil. See `pr-poller/current-github-login`."
  poller/current-github-login)

(def ^{:stratum 0} fetch-pr-comments
  "Fetch all comments for a PR (review + issue comments).
   Returns DAG result with :comments vector."
  poller/fetch-pr-comments)

(def ^{:stratum 0} post-pr-comment
  "Post an issue comment on a PR.
   Returns DAG result with :comment-posted true."
  poller/post-comment)

(def ^{:stratum 0} load-watermarks
  "Load the polling watermarks saved for a repo: (load-watermarks \"owner/name\")
   → {:repo-slug :prs}, or an anomaly when the slug or the file is unusable."
  poller/load-watermarks)

(def ^{:stratum 0} save-watermarks!
  "Merge watermarks (as load-watermarks returns them) into those saved for
   their repo, under a file lock. The merged watermarks or an anomaly."
  poller/save-watermarks!)

;; PR Monitor Loop (autonomous comment resolution)
(def ^{:stratum 0} create-pr-monitor
  "Create a PR monitor loop state.

   Required config keys:
   - :worktree-path — path to git repo
   - :self-author — miniforge's GitHub login

   Optional config keys:
   - :repo-slug — owner/name keying the state on disk (default: resolved
     from :worktree-path with gh)
   - :poll-interval-ms — polling interval (default 60000)
   - :event-bus — event bus for TUI visibility
   - :logger — structured logger
   - :generate-fn — LLM generation function
   - :max-fix-attempts-per-comment — per-comment limit (default 3)
   - :max-total-fix-attempts-per-pr — per-PR limit (default 10)
   - :abandon-after-hours — time limit (default 72)

   Returns monitor state atom.

   Example:
     (def m (create-pr-monitor {:worktree-path \"/repo\"
                                :self-author \"miniforge[bot]\"
                                :generate-fn my-llm-fn}))"
  monitor/create-monitor)

(def ^{:stratum 0} run-pr-monitor-loop
  "Run the PR monitor loop continuously.

   Polls open PRs, classifies comments, routes to handlers.
   Runs until stopped, budget exhausted, or no open PRs remain.

   Arguments:
   - monitor: Monitor state atom (from create-pr-monitor)
   - author: GitHub login to filter PRs by

   Returns evidence summary when loop completes."
  monitor/run-monitor-loop)

(def ^{:stratum 0} stop-pr-monitor-loop
  "Stop a running PR monitor loop gracefully."
  monitor/stop-monitor-loop)

(def ^{:stratum 0} pr-monitor-evidence
  "Get current evidence from the PR monitor."
  monitor/monitor-evidence)

(def ^{:stratum 0} pr-monitor-running?
  "Check if the PR monitor loop is currently running."
  monitor/monitor-running?)

;; PR Monitor Budget
(def ^{:stratum 0} create-pr-budget
  "Create a budget tracker for a PR.
   Returns budget state map."
  mbudget/create-budget)

(def ^{:stratum 0} budget-summary
  "Get budget status summary for events and logging."
  mbudget/budget-summary)

(def ^{:stratum 0} any-budget-exhausted?
  "Check if any budget dimension is exhausted.
   Returns nil if OK, or :comment-limit :pr-limit :time-limit."
  mbudget/any-budget-exhausted?)

;; PR Monitor Events
(def ^{:stratum 0} monitor-event-types
  "Valid PR monitor loop event types (:pr-monitor/*)."
  mevents/monitor-event-types)

;; PR Monitor Config
(def ^{:stratum 0} monitor-defaults
  "Return the shared PR monitor defaults map."
  mconfig/monitor-defaults)

;; PR Monitor Worklist
(def ^{:stratum 0} WorklistEntry
  "Malli schema for the persisted work-list EDN written to disk.

   - :worklist/repo-key   — 12-hex-char prefix of SHA-256(remote-origin-url)
   - :worklist/prs        — vector of WorklistPrEntry maps
   - :worklist/updated-at — last-write instant

   Each PR entry carries its own :pr/poll-interval and
   :pr/abandon-after-hours so no operational literal is hard-coded
   in the component (rule 8)."
  mworklist/WorklistEntry)

(def ^{:stratum 0} worklist-path
  "Compute the absolute path for the work-list EDN file.

   Arguments:
   - home-dir — miniforge home directory (from app-config/home-dir)
   - rkey     — repo key returned by `worklist-repo-key`

   Returns: <home-dir>/pr-monitor/<rkey>.edn"
  mworklist/worklist-path)

(def ^{:stratum 0} worklist-repo-key
  "Derive a stable, filesystem-safe key from `remote-url` (e.g. the
   value of `git remote get-url origin`).

   Returns a 12-character lowercase hex prefix of the SHA-256 digest."
  mworklist/repo-key)

(def ^{:stratum 0} persist-worklist!
  "Validate `entry` against WorklistEntry and write it as EDN to `path`.
   Creates parent directories as needed.

   Returns:
   - `(schema/success :worklist entry)` on success.
   - `(schema/failure :worklist <msg>)` on validation or I/O failure."
  mworklist/persist-worklist!)

(def ^{:stratum 0} load-worklist
  "Read and validate a WorklistEntry EDN from `path`.

   Returns:
   - `(schema/success :worklist entry)` on success.
   - `(schema/failure :worklist <msg>)` when path is missing, unreadable,
     or content does not satisfy WorklistEntry."
  mworklist/load-worklist)

(def ^{:stratum 0} prune-closed-prs
  "Remove merged or closed PR entries from `entry` by querying GitHub.

   For each PR in `:worklist/prs`, shells `gh pr view <number> --repo
   <repo> --json state`. Drops entries whose state is not \"OPEN\".

   Returns:
   - The pruned WorklistEntry when all `gh` calls succeed (may be the
     original map when every PR is still open).
   - An anomaly map if any `gh` invocation fails — worklist is left
     unchanged rather than silently dropping unchecked PRs."
  mworklist/prune-closed-prs)

;; PR Comment Responder
(def ^{:stratum 0} parse-pr-url
  "Extract owner, repo, and PR number from a GitHub PR URL.
   Returns {:owner :repo :number} or nil."
  responder/parse-pr-url)

(def ^{:stratum 0} respond-to-comments!
  "Fetch review comments, fix them, push, reply, and resolve.

   Arguments:
   - pr-url: GitHub PR URL
   - worktree-path: Path to local git checkout on the PR branch
   - run-fix-fn: (fn [spec opts] result) — runs a fix workflow
   - push-fn: (fn [] bool) — pushes changes to remote
   - opts: Additional options passed to run-fix-fn

   Returns:
   {:pr-number :comments-found :files-processed :fixes :pushed?}

   Returns an anomaly map unchanged when the PR URL is invalid or PR
   comment fetching fails.

   Example:
     (respond-to-comments!
       \"https://github.com/org/repo/pull/123\"
       \"/path/to/worktree\"
       (fn [spec opts] (run-workflow-from-spec! spec opts))
       (fn [] (zero? (:exit (sh \"git\" \"push\"))))
       {:quiet true})"
  responder/respond-to-comments!)

(def ^{:stratum 0} build-fix-spec
  "Build a workflow spec from a group of review comments on a file."
  responder-fix/build-fix-spec)

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Quick example: Full PR lifecycle

  ;; 1. Create event bus
  (def bus (create-event-bus))

  ;; 2. Create controller
  (def ctrl (create-controller
             (random-uuid) (random-uuid) (random-uuid)
             {:task/id (random-uuid)
              :task/title "Add user login"
              :task/acceptance-criteria ["Login endpoint works"
                                         "Session stored correctly"
                                         "Tests pass"]}
             :worktree-path "/path/to/repo"
             :event-bus bus
             :generate-fn (fn [_task _ctx]
                            {:artifact {:code/files [{:path "src/login.clj"
                                                      :content "(defn login [])"}]}
                             :tokens 100})))

  ;; 3. Run lifecycle
  ;; (run-lifecycle! ctrl {:code/files [...]})

  ;; Triage example
  (triage-comments
   ["LGTM!"
    "Please add error handling for nil input"
    "Nice work overall"
    "This needs a security review - possible SQL injection"])
  ; => {:actionable [{...} {...}] :non-actionable [{...} {...}] ...}

  ;; CI status computation
  (compute-ci-status
   [{:name "tests" :state "COMPLETED" :conclusion "SUCCESS"}
    {:name "lint" :state "COMPLETED" :conclusion "FAILURE"}])
  ; => {:status :failure :passed [...] :failed [...] ...}

  ;; Comment classification example
  (categorize-comment {:body "Please fix the null pointer" :author "alice"
                       :author-association "MEMBER"})
  ; => {:category :change-request :confidence :medium :method :heuristic ...}

  (categorize-comments [{:body "Add tests" :author "alice" :author-association "MEMBER"}
                        {:body "LGTM!" :author "bob" :author-association "OWNER"}
                        {:body "Why this approach?" :author "charlie"
                         :author-association "COLLABORATOR"}
                        {:body "Security scan ok" :author "codeql[bot]"}])
  ; => {:change-requests [...] :questions [...] :approvals [...] ...}

  ;; PR monitor loop example
  (def m (create-pr-monitor
          {:worktree-path "/path/to/repo"
           :self-author "miniforge[bot]"
           :generate-fn (fn [_prompt] "mock response")
           :event-bus bus}))

  ;; Start loop in background
  ;; (future (run-pr-monitor-loop m "miniforge[bot]"))

  ;; Stop gracefully
  ;; (stop-pr-monitor-loop m)

  ;; Get evidence
  (pr-monitor-evidence m)
  ; => {:comments-received 5 :comments-addressed 3 :fixes-pushed [...] ...}

  ;; Monitor worklist example
  (let [rkey (worklist-repo-key "https://github.com/org/repo.git")
        path (worklist-path (System/getenv "MINIFORGE_HOME") rkey)]
    (persist-worklist! path
                       {:worklist/repo-key   rkey
                        :worklist/prs        [{:pr/url              "https://github.com/org/repo/pull/42"
                                               :pr/number           42
                                               :pr/repo             "org/repo"
                                               :pr/added-at         (java.util.Date.)
                                               :pr/poll-interval    60
                                               :pr/abandon-after-hours 72}]
                        :worklist/updated-at (java.util.Date.)}))
  ; => {:success? true :worklist {...}}

  :leave-this-here)
