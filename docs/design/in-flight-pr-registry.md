<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# In-flight PR, branch and task-claim registry

Status: **proposed, not scheduled.** Written 2026-05-22 as a work spec and never merged. Rewritten 2026-12-24 against
main. No code exists for it. When it is scheduled, its milestones become work specs. The specs cited are in
`specs/normative/`.

## Problem

Runs cannot see each other's in-flight work. On 2026-05-21 and 05-22 one root cause, a false ERROR/WARN in
artifact-session reporting, produced eight merged PRs. Miniforge runs opened five of them, each changing
artifact-session code or its tests: #954, #955, #960, #961 and #962. A three-way split of a dogfood run's work
covered the same finding: #956, #957 and #958.
Concurrent sessions fixing the same finding is the same gap one level up.

Producers of branches and PRs have no shared, durable registry that they write as they go and that others read. The
closest primitive is the per-run branch registry (`dag-executor` `branch_registry.clj`). The DAG loop
(`ai.miniforge.workflow.dag-loop/execute-dag-loop`) fills it only after a batch completes. Sibling tasks in one batch
cannot see each other's claims while they run, and separate runs cannot see each other at all. GitHub is the only
durable record of what is open. The code that asks it either takes a branch or PR it already has, or lists PRs by
repository or author. Release's `find-pr!` looks up the PR for the run's own head branch (`pr-lookup/lookup-argv`), and
the CLI's `pr` commands read a PR by number, directly or through `pr-lifecycle`. pr-sync, the PR poller's
`poll-open-prs` (which `mf pr review-monitor` calls), the dashboard's trains, and the CLI's `pr list`, fleet, TUI and
web views list PRs by repository or author: open ones, or for pr-sync's `fetch-prs-by-state` the state it is given.
Nothing asks which open PRs, from this run or another, share a task's intent, and no PR records an intent.

The same gap leaves work stranded: a run that dies mid-task leaves its task orphaned. A claim that times out would let
recovery find it, within the limits N2-delta §11 sets (below).

## What main has today

1. **Per-run branch registry.** `execute-dag-loop` creates one per run and registers each batch's persisted branches
   after the batch. It does not span runs.
2. **Release idempotency per run.** `ai.miniforge.release-executor.effects` runs the push and PR creation as effect
   transactions, keyed on the run's lineage, the task, the subject and the attempt. A record left mid-effect is
   reconciled by asking the remote. `step-create-branch` reuses the run's own branch, and PR creation reuses the open
   PR for the head branch (`find-pr!`). One run's retry or resume cannot open a second PR. Two runs with the same
   intent still open two.
3. **Resume skips finished DAG tasks.** `workflow-resume` restores the completed task ids
   (`restored-completed-dag-tasks`), and the DAG loop starts from them as `:pre-completed-ids`. This works within one
   run and does not ask what other runs landed.
4. **One owner per run.** `ai.miniforge.workflow.run-owner-lock` holds an OS file lock on the run id for the run's
   lifetime, so a resume or launcher retry cannot run the same run twice. It keys on run id, not intent.
5. **Open-PR discovery.** `pr-sync`'s interface functions `fetch-open-prs` and `fetch-prs-by-state` list one repo's
   PRs, and `fetch-all-fleet-prs` lists them for every fleet repo. For a GitHub repo they wrap the core functions
   `fetch-open-github-prs` and `fetch-github-prs`, which call `gh`. Only the TUI uses them (`tui-views` calls
   `fetch-all-fleet-prs`), not the planner or release.
6. **Planner.** `ai.miniforge.agent.planner.plan/parse-plan-response` parses the plan. No step consults open PRs or
   other runs.
7. **Snowflake ids.** `ai.miniforge.event-stream.snowflake` generates time-sortable event ids: 41-bit milliseconds,
   a 10-bit worker id leased under `~/.miniforge/events/.workers/`, and a 12-bit sequence. It carries no spec id or
   intent hash.
8. **N2-delta.** §10 forbids a resumed run from repeating a completed phase's side effects, such as commits and PRs.
   §11 makes recovery after a full stop a new run with operator authorization. The old runtime must be fenced and its
   effects reconciled before any new effect. Re-acquiring another run's work, as below, must stay inside those rules.

## Design

A read-through, write-through registry in a new `pr-registry` component mediates PR and branch state between runs and
the Git host. It also serves as a claim system that prevents duplicate sibling PRs.

Cache layers:

1. **L1, in process, per run.** An atom held by the DAG loop, next to today's branch registry. Siblings see each
   other's claims and facts at once. Never durable: every claim write goes through L2 first.
2. **L2, Datalevin, per repo, across processes.** The source of truth for in-flight claims. Its ACID transactions
   resolve conflicts: the first claim to commit wins, and a later writer yields. The May text proposed the knowledge
   store's Datalevin instance, but the knowledge store does not use Datalevin, then or now. Datalevin backs the artifact
   store (`artifact` `datalevin_store.clj`, JVM only) and `pipeline-pack-store`, and the `datalevin` component wraps
   it. L2 needs its own database or one of those.
3. **L3, GitHub or GitLab.** Authoritative for landed PRs. Read through on an L2 miss or a stale entry, bounded by a
   TTL: 30 s for hot intents, 5 min for cold.

Identity: a task-level snowflake that encodes spec id, intent hash and a counter, and is time-sortable, collision-safe
and decodable. The event-stream generator above has the time-sortable layout and the worker lease, but not the intent
fields. Extend it, or reuse its lease.

Claim FSM:

```text
nil ──claim──▶ :claimed ──start──▶ :working ──complete──▶ :finished
                 │                    │
               TTL│                   ├──abort──▶ :failed ─────────────────────────────────┐
                 ▼                    │                                                    ▼
             (cleared)                └──liveness signal lost──▶ :suspect ──fenced and──▶ (cleared,
                                                                 (blocks)     reconciled     checkpoint
                                                                                             recoverable)
```

The planner issues one claim per DAG task at fan-out. `:claimed` has a short TTL (default 5 min), covering only the gap
until work starts; no work has started, so clearing it leaves nothing to recover. `start` commits only while the claim
is still the caller's, so a claimant whose claim expired cannot start. A `:working` claim holds until `:finished`,
`:failed`, or a lost liveness signal. An abort is the run's own report that it stopped the task, so `:failed` clears
the claim; a reservation the task left pending is still settled as below. Liveness is pluggable through
`:claim/heartbeat-source`. V1 uses existing stall
signals: the agent stream watchdog (`ai.miniforge.agent.stream-watchdog`), the progress monitors
(`ai.miniforge.agent.meta.progress-monitor`, `ai.miniforge.llm.progress-monitor`), and the run owner lock, which the OS
releases when its process dies. The May text named a workflow-runner `kill-workflow` signal, which main does not have.

A lost liveness signal does not show that the old runtime has stopped. The stream watchdog, for one, emits its stall
event even when its `kill-fn` throws: its check task logs the failure and goes on. So a lost signal moves the claim to
`:suspect`, which still blocks every other claim on the intent. It clears only once the old runtime is fenced and its
effects reconciled, as N2-delta §11 requires. That gate applies to every new owner of the intent, a fresh run as well
as a recovery from the checkpoint.

Write-through reuses the artifact-session promotion channel (container, worktree, MCP), not a parallel pipeline.
Release submits a release-claim artifact. The registry observes it, writes the branch and PR through the release
executor, records the fact, and settles the claim.

The host call and the L2 fact cannot commit atomically. The effect transaction (`effect-transaction.commit`) persists a
`:committing` record before it calls the host and records the outcome after, so a crash between the host accepting the
PR and that record leaves the effect `:committing`, its outcome unknown. The registry therefore writes a pending
reservation to L2 before dispatch: the claim, its branch and its intent hash. The reservation blocks conflicting claims
until the outcome is known. Reconciliation settles a reservation left pending:

1. A reservation whose effect record never reached `:committing` has made no host call yet, but its run can still
   make one: the release executor's `effects/settle!` commits a `:proposed` record without reading L2. So reading the
   record's state is not enough to release it. It is released once its dispatch is fenced, as for `:suspect` (the old
   runtime has stopped and cannot resume), or once the effect is cancelled in the same L2 transaction that releases the
   reservation and the effect transaction refuses to move a cancelled record to `:committing`. Today's effect
   transaction reads no cancellation, so V1 releases only after fencing.
2. One at `:committing` has an unknown outcome. Reconciliation looks the branch up on the host and records the PR fact
   when a PR is listed. A miss does not release it: the lookup can lag a creation the host accepted, which is why
   `step-create-pr` settles a pending creation by lookup and relies on GitHub keeping one open PR per head branch.
   That protects one branch only. Released on a miss, the reservation would let another run claim the intent and open
   a PR on its own branch. The reservation is kept until its dispatch is fenced and the outcome is known to be no
   effect, or an operator settles it.

Reconciliation never opens a second PR.

Conflict at claim time: the first committed L2 transaction wins. The loser becomes a "wait for PR #N" task downstream
of the winner, or is dropped when redundant. Snowflake order is informational, not the arbiter.

Intent-hash dedup: each task carries a hash of its normalized intent. The planner and release call `lookup-by-intent`
and `lookup-by-branch` before they create work.

Cross-process notify: registry transitions are event-stream events. Its file sink writes transit files named by
snowflake under `~/.miniforge/events/`, which the TUI and dashboard read. The dashboard WebSocket can carry them with
lower latency, and the event-stream `fleet` sink covers off-box observers. No GitHub webhooks in V1.

## Milestones

1. **M1, observation only.** Component `pr-registry` with the snowflake generator, the L2 schema (mutable until the
   first full dogfood run, then frozen), and read-only `lookup-by-intent` and `lookup-by-branch`. On an L2 miss,
   `lookup-by-branch` reads through to GitHub with a lookup scoped to the head branch, as release's
   `pr-lookup/lookup-argv` does (`gh pr list --head <branch> --state all`). `pr-sync`'s `fetch-prs-by-state` does not
   serve: its `gh pr list` has no `--head` and no `--limit`, so it returns gh's default first 30 PRs, and an open PR
   past them would be a false miss. `lookup-by-intent` reads L2 only: the PRs `fetch-prs-by-state` returns carry no
   intent metadata (its `gh pr list` fields and `provider-pr->train-pr` have none), and no PR on the host records an
   intent hash today. No consumer yields yet.
2. **M2, claims and write-through.** A `:claim` artifact, promoted like the phase artifacts
   (`ai.miniforge.agent.artifact-session`; the promotion message templates now live in `artifact-session.parsing`).
   The claim FSM in `ai.miniforge.pr-registry.claim`, with `:claim/id`, `:claim/spec-id`, `:claim/intent-hash`,
   `:claim/state`, `:claim/workflow-id`, `:claim/task-id`, timestamps, `:claim/expires-at`, `:claim/heartbeat-source`,
   and the branch and PR number when known. The release executor's `create-pr!` (`release-executor` `sandbox.clj` and
   `git.clj`) runs under the pending reservation above and records the PR fact once the outcome is known. It
   also publishes the task's intent hash on the PR, in the provenance frontmatter `with-provenance` prepends to its
   body. Both writers of the body apply `with-provenance`: `step-create-pr`, and `step-update-pr-body`, which replaces a
   degraded body with `render-pr-body-fallback`'s without reading the first. A trailer added only at creation would be
   lost there. `with-provenance` returns a body that already opens with `---\n` unchanged, so M2 changes it to insert
   the hash into that frontmatter, or replace the hash already there, and keep its other fields; otherwise a body with
   its own frontmatter would carry no hash. The intent read-through lists every result, by paging or by a search on
   the hash, not the first 30 PRs, so `lookup-by-intent` can read through for PRs opened from M2 on. A PR without the
   hash, including every PR opened before M2, is matched by branch only. The DAG loop's L1 atom mirrors L2 for the
   run.
3. **M3, dedup consumers.** The planner, after `parse-plan-response`, replaces a task whose intent has a winning claim
   with a "wait for PR #N" marker, or drops it when the open PR covers it. Release, in `step-create-branch`, yields
   with a typed anomaly on a duplicate branch or intent, so the DAG can re-target the task. Resume
   (`ai.miniforge.workflow-resume.core/reconstruct-context`) asks the registry what landed during the pause and marks
   those tasks superseded.
4. **M4, coalescing, opt-in.** When two open PRs share an intent hash and their diffs overlap past a threshold, a
   `:coalesce-prs` workflow builds one PR from the better parts of each, closes both as superseded, and carries over
   unresolved review threads. A human triggers it until the selector is trusted. The May text had a PR shepherd raise
   candidates. Main has no PR shepherd; the nearest code is `pr-lifecycle` (its controller and PR poller) and the
   `:pr-monitor` event types.
5. **M5, notify.** Every registry transition is an event-stream event, as above, on the existing transport. The
   subscribers need code to show them: the TUI's `tui-views.subscription/translate-event` returns nil for an event
   type it does not know, so M5 adds translation and display for the registry events in the TUI and the dashboard.

## Constraints

1. L1 is per run and never durable. Every claim write commits to L2 before L1 mirrors it.
2. L2 is the source of truth for in-flight claims. The Git host is the source of truth for landed PRs.
3. L2 transactions resolve conflicts. No separate first-write-wins shim.
4. A lost liveness signal clears nothing and authorizes nothing: the claim stays, as `:suspect`, and blocks other
   claims until the old runtime is fenced and its effects reconciled. Any new owner of the intent, a fresh run or a
   recovery of the checkpoint, waits for that. Recovering the checkpoint also follows the rest of N2-delta §11: a new
   run and operator authorization. A pending reservation is kept on a host miss, as above.
5. Write-through reuses the artifact-session promotion channel and the release effect transactions.
6. M1 changes no behaviour, so the read path can be dogfooded first.
7. Tests simulate concurrent runs: the first L2 transaction wins, and the loser yields without a retry storm.

## Acceptance criteria

1. M1: `lookup-by-branch` finds an open PR by read-through, and a miss fills L2 transactionally. `lookup-by-intent`
   finds a claim in L2.
2. M1: snowflake ids sort by time, decode to spec id, intent hash and counter, and stay unique across 10⁴ concurrent
   generations.
3. M2: of two simultaneous claims on one intent, exactly one commits and the other yields. A PR body with its own
   frontmatter, and one `step-update-pr-body` replaced, both carry the intent hash, and the frontmatter keeps its other
   fields.
4. M2: a run killed after the host accepts a PR and before its outcome is recorded leaves a pending reservation that
   blocks conflicting claims. Reconciliation records the PR fact for it, and no second PR is created.
5. M3: a duplicate-intent task becomes a marker naming the existing PR, visible in the plan artifact. Release yields on
   a duplicate with a typed anomaly. Resume marks tasks whose intent landed as superseded.
6. M4: two matching open PRs are flagged, and the opt-in coalescer produces one PR and closes both.
7. M5: registry transitions appear in the event stream, and the TUI and dashboard show them.
8. A run killed while `:working` leaves a `:suspect` claim that blocks a fresh run on the same intent until the old
   runtime is fenced, and is then recoverable under N2-delta §11.
9. Two concurrent dogfood runs on one intent: one opens a PR, and the other yields with telemetry.

## Open questions

1. **What a dependent of a dropped or "wait for PR #N" task builds on (M3).** On main, a task with one parent forks from
   the parent's branch in the run's branch registry. `resolve-base-branch` falls back to the spec's default branch when
   the parent registered none. A dependent of a dropped task would then fork from the default branch without the open
   PR's code, and its PR would not stack on that PR. Options:
   1. Register the winning PR's head branch under the dropped task's id: `:branch`, after fetching it to the host, and
      `:pr-branch` for the PR base. Dependents fork from it and stack on it. The other run can still push to or rebase
      that branch, so a dependent can start from a tip that later moves.
   2. The marker completes only when the PR merges, and dependents then fork from the default branch, which has the
      code. Dependents wait as long as the review takes. A PR closed unmerged fails the marker, and the DAG loop
      marks every task that depends on it, directly or not, as failed (`dag-finalize/propagate-failures`).
   3. Drop a task only when no task in the plan depends on it. Otherwise it becomes a marker under option 1 or 2.

   Whichever is chosen, a dropped or marker parent must not reach the silent fallback to the default branch.
2. **How a task queued behind its dependencies keeps its claim (M2).** The planner claims every DAG task at fan-out,
   and `:claimed` holds for 5 min. A task whose dependencies run longer reaches dispatch with its claim expired, and
   `start` refuses it. Options:
   1. Claim at dispatch, not at fan-out. The planner still looks intents up at fan-out to dedupe. If another run claims
      the intent in between, the task takes the conflict path at dispatch: a "wait for PR #N" marker, or dropped.
   2. A `:queued` state for fan-out claims, held while the run's liveness signal (`:claim/heartbeat-source`) holds,
      not for a fixed TTL, that moves to `:claimed` at dispatch. Unlike `:working`, a lost signal may clear it: no work
      has started, and `start` refuses a claimant that no longer holds the claim.
   3. The DAG loop renews the TTL of its unstarted claims on each pass. A loop that stalls stops renewing, and they
      expire as `:claimed` does now.

   Under each option, a task whose claim expired before dispatch claims again. It proceeds when the intent is free and
   takes the conflict path when another run holds it.
