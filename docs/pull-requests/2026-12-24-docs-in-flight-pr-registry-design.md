<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(design): propose an in-flight PR and task-claim registry

## Overview

This PR adds `docs/design/in-flight-pr-registry.md`, a design proposal
with the status "proposed, not scheduled". It describes a `pr-registry`
component that runs share. Each run would record which branches, PRs and
task claims it has in flight, and check that record before it creates
work, so two runs, or two tasks of one run, do not open duplicate PRs
for the same intent. The proposal covers three cache layers (in process,
Datalevin, Git host), a task-claim FSM, intent-hash dedup and five
milestones. No code changes.

## Motivation

The design was written on 2026-05-22 as
`work/in-flight-pr-registry.spec.edn`, on the branch
`chris/in-flight-pr-registry-spec` (commit d0c1b3c5e, also on GitHub).
That branch never became a PR. The spec answers a real gap: in May one
root cause produced eight merged PRs, five of them opened by miniforge
runs (#954, #955, #960, #961, #962) and three by a split of a dogfood
run's work (#956, #957, #958), and main still has nothing that stops
two runs with the same intent from each opening a PR.

It lands as a design doc, not a work spec. Per `agents.md`, work specs
are task context for agents. This one is not scheduled, and a work spec
that nobody is executing would read as live work. #3327 already
points the `workflow-resume` comments that cited the missing spec at the
fix they meant, #967.

The May text also broke repo rules and has gone stale. It cited line
numbers, paths main does not have, and agent memory files, and some of
the code it rested on has changed since May. The rewrite:

1. Names functions and namespaces instead of line numbers.
2. Replaces each path main lacks with its current equivalent, or says
   there is none: the knowledge store never used Datalevin, there is no
   workflow-runner `kill-workflow` signal, and there is no PR shepherd
   (the nearest code is `pr-lifecycle`).
3. Drops the references to agent memory files.
4. Adds a "What main has today" section, checked against `github/main`:
   the per-run branch registry in the DAG loop, the release executor's
   effect transactions and `find-pr!` reuse, resume's restored DAG task
   ids, the run owner lock, `pr-sync`'s open-PR listing (used only by
   the TUI), the planner's plan parsing, the event-stream snowflake ids,
   and N2-delta §10 and §11. None of these spans runs or keys on intent.
5. Ties claim recovery to N2-delta §11. A lost liveness signal
   authorizes nothing, and, after the second review below, clears
   nothing either.
6. Corrects three claims, after review, that main does not support:
   1. The May text had the PR fact land in the same effect transaction
      as the PR's creation, so no PR could exist without an L2 fact. The
      host call and the L2 write cannot commit atomically: the effect
      transaction persists `:committing` before the host call and the
      outcome after it. The doc now has a pending L2 reservation written
      before dispatch, which blocks conflicting claims, and
      reconciliation by branch that never opens a second PR. Acceptance
      criterion 4 tests that recovery.
   2. M1's `lookup-by-intent` read through to GitHub, but the PRs
      `pr-sync` returns carry no intent metadata. M1 now reads through by
      branch only. M2 publishes the intent hash as a trailer in the PR
      body, and a PR without it is matched by branch.
   3. M5 promised that the TUI and dashboard show registry events with
      no code changes. The TUI ignores event types it does not know, so
      M5 now adds their translation and display.

7. Corrects four more after the second review:
   1. Reconciliation released a pending reservation when the branch
      lookup found no PR (thread 5054361003). A lookup can lag a
      creation the host accepted; `step-create-pr` settles a pending
      creation by lookup for that reason, and relies on GitHub keeping
      one open PR per head branch, which does not stop another run
      opening a PR on its own branch. Now a reservation is released only
      when its effect record never reached `:committing`, so no host
      call was made. One at `:committing` stays until a lookup finds the
      PR, or its dispatch is fenced and the outcome is known to be no
      effect, or an operator settles it.
   2. A lost liveness signal cleared a `:working` claim
      (thread 5054458854). A stall signal does not show that the old
      runtime stopped: the stream watchdog emits its stall event even
      when its `kill-fn` throws. The FSM now moves the claim to
      `:suspect`, which keeps blocking other claims until the old
      runtime is fenced and its effects reconciled, and constraint 4
      applies that to every new owner, a fresh run as well as a
      recovery. Acceptance criterion 8 follows.
   3. M1's branch read-through used `fetch-prs-by-state`, whose
      `gh pr list` has no `--head` and no `--limit`, so it returns gh's
      default first 30 PRs (thread 5054458882). M1 now uses a lookup
      scoped to the head branch, as release's `pr-lookup/lookup-argv`
      does, and M2's intent read-through lists every result.
   4. M2 put the intent hash in a trailer at creation only
      (thread 5054458911). `step-update-pr-body` replaces a degraded
      body with `render-pr-body-fallback`'s without reading the first,
      so the trailer would be lost. The hash now goes in the provenance
      frontmatter, which both `step-create-pr` and `step-update-pr-body`
      apply through `with-provenance`.
8. After the third review: `with-provenance` returns a body that
   already opens with frontmatter unchanged, so the hash would be
   missing from such a body (thread 5055017778). M2 now inserts the hash
   into existing frontmatter, or replaces the one there, and keeps the
   other fields. Acceptance criterion 3 covers both a body with its own
   frontmatter and one `step-update-pr-body` replaced.
9. After the fourth review: Copilot's overview asked two questions the
   design did not answer. What does a dependent of a dropped or
   superseded task build on, and how does a task queued behind its
   dependencies proceed once its 5 min claim expires? Both are now open
   questions in the design, each with its options. Neither is decided
   here.
10. After the fifth review: Copilot's overview said the design may
    conflate GitHub lookups main already makes with the missing
    cross-run, intent-aware discovery. The problem statement said
    nothing at run time asks GitHub, which the design's own account of
    release contradicts. It now says what does ask: release's `find-pr!`
    for the run's own head branch, and the CLI's `pr` commands for a PR
    by number. pr-sync, the PR poller's `poll-open-prs`, the dashboard's
    trains, and the CLI's `pr list` and fleet commands list open PRs by
    repository or author. What is missing is a lookup by intent across
    runs.
11. After the sixth review: Copilot's overview asks for human review of
    the registry's ownership and recovery guarantees. Concurrent claims
    may overwrite ownership, and an uncertain call or an interrupted L2
    write may leave a reservation unsettled. This revision leaves the
    design as it is for that review. A check of each claim against main
    corrected three: the May PRs (eight, five from miniforge runs), what
    fails a marker's dependents (`dag-finalize/propagate-failures`, not
    `skip-dependent-tasks`, which nothing in main's source calls), and
    where the May branch lives (also on GitHub). It also names more PR
    listings on main: the TUI, the CLI's web view and
    `mf pr review-monitor`, through `poll-open-prs`, list PRs too, and
    pr-sync's `fetch-prs-by-state` lists the state it is given, not only
    open ones.
12. After the seventh review (thread 5061933585): reconciliation
    released a reservation whose effect never reached `:committing` on
    that state alone. The run that made it can still resume, and the
    release executor's `effects/settle!` commits a `:proposed` record
    without reading L2, so a second run could claim the intent meanwhile.
    Such a reservation is now released only after its dispatch is
    fenced, or once the effect is cancelled in the L2 transaction that
    releases it and the effect transaction refuses a cancelled record.
    V1 releases only after fencing, since today's effect transaction
    reads no cancellation.

The rest of the design is unchanged: the `pr-registry` component, the
L1, L2 and L3 cache layers, the claim states other than `:suspect`, and
intent-hash dedup.

## Changes in Detail

| File | Change |
|------|--------|
| `docs/design/in-flight-pr-registry.md` (new) | The proposal: problem, what main has today, design, claim FSM, milestones M1 to M5, constraints, acceptance criteria, open questions. |
| `docs/pull-requests/2026-12-24-docs-in-flight-pr-registry-design.md` (new) | This document. |

## Testing Plan

Documentation only. Each code reference was checked on `github/main`:

1. The functions exist where cited: `execute-dag-loop`,
   `step-create-branch` (`release-executor` `core.clj`), `find-pr!` and
   `create-pr!` (`release-executor` `git.clj` and `sandbox.clj`),
   `restored-completed-dag-tasks` and `reconstruct-context`
   (`workflow-resume` `core.clj`), `parse-plan-response`
   (`agent` `planner/plan.clj`), and `fetch-open-prs`,
   `fetch-prs-by-state` and `fetch-all-fleet-prs` (`pr-sync`
   `interface.clj`), which wrap the core functions
   `fetch-open-github-prs` and `fetch-github-prs`.
2. The namespaces exist: `run-owner-lock`, `stream-watchdog`, both
   progress monitors, `artifact-session.parsing`, `release-executor`
   `effects`, the event-stream `snowflake` and `fleet` sink, and
   `pr-lifecycle`'s controller and PR poller.
3. Datalevin is a dependency of `artifact`, `datalevin` and
   `pipeline-pack-store` only.
4. No code on main matches `kill-workflow` or a PR shepherd.
5. Only `tui-views` requires `pr-sync` (its PR persistence calls
   `fetch-all-fleet-prs`, which lists open PRs per repo).
6. `effect-transaction.commit`'s `execute!` advances the record to
   `:committing` before it calls the effect and records the outcome
   after.
7. `fetch-github-prs` asks `gh pr list` for no body or labels, and
   `provider-pr->train-pr` returns no intent field.
8. `tui-views.subscription/translate-event` returns nil for an event
   type it does not list.
9. `step-create-pr`'s docstring and its reconciling lookup handle a
   lookup that lags a creation, and rely on GitHub's one open PR per
   head branch.
10. `stream-watchdog`'s check task catches a `kill-fn` exception, logs
    `:stream/kill-fn-failed`, and then emits the stall event.
11. `fetch-github-prs` runs `gh pr list --repo <repo> --state <state>
    --json ...` with no `--head` or `--limit`;
    `pr-lookup/lookup-argv` runs `gh pr list --head <branch> --state
    all --limit 20`.
12. `step-update-pr-body` sends `with-provenance` of
    `render-pr-body-fallback`'s body, and `with-provenance` prepends the
    provenance frontmatter unless the body already opens with one, in
    which case it returns the body unchanged.
13. `resolve-base-branch` returns the default branch for a one-parent
    task whose parent registered no branch, and the DAG loop's
    `dag-finalize/propagate-failures` marks every task that depends,
    directly or not, on a failed task as failed.
14. Every `gh pr view` and `gh pr list` in `components/*/src` and
    `bases/*/src` selects a PR by number (`pr-lifecycle`, the CLI's
    `pr` commands), by head branch (release's `pr-lookup`, the CLI
    catalog's `find-pr`), or by the checked-out branch (release's
    `git.clj`), or lists PRs by repo or author (`pr-sync`,
    `pr-lifecycle`'s poller, the dashboard's trains, the CLI's
    `pr list`, fleet, TUI and web views). None selects by intent.
15. `markdownlint` passes on the design doc.
16. `effects/settle!` in `release-executor/effects.clj` commits a
    `:proposed` record through `fx/commit!` and reads no L2 state, and
    `effects/transact!` settles any record it finds that is neither
    spent nor done.

## Deployment Plan

None. Nothing reads the doc at run time.

## Related Issues/PRs

1. #3327: rewrites the `workflow-resume` comments that cited the missing
   work spec.
2. #967: the fix those comments now cite.
3. #954, #955, #960, #961, #962 (miniforge runs) and #956, #957, #958
   (a dogfood split): the PRs that prompted the design.
4. N2-delta §10 and §11: limits on resume and recovery that the claim
   FSM must respect.

## Checklist

- [x] Apache 2.0 header on both new files
- [x] No line numbers, no paths main lacks, no agent memory references
- [x] Each code reference checked on `github/main`
- [x] Status stated at the top: proposed, not scheduled
