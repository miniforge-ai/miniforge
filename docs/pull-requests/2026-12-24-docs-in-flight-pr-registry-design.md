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
`work/in-flight-pr-registry.spec.edn`, on the local branch
`chris/in-flight-pr-registry-spec` (commit d0c1b3c5e). That branch never
became a PR. The spec answers a real gap: in May the planner fanned one
root cause into five sibling PRs (#954, #956, #957, #958, #962), and
main still has nothing that stops two runs with the same intent from
each opening a PR.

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
5. Ties claim recovery to N2-delta §11: a lost liveness signal clears a
   claim but authorizes nothing.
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

The rest of the design is unchanged: the `pr-registry` component, the
L1, L2 and L3 cache layers, the claim FSM, and intent-hash dedup.

## Changes in Detail

| File | Change |
|------|--------|
| `docs/design/in-flight-pr-registry.md` (new) | The proposal: problem, what main has today, design, claim FSM, milestones M1 to M5, constraints, acceptance criteria. |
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

## Deployment Plan

None. Nothing reads the doc at run time.

## Related Issues/PRs

1. #3327: rewrites the `workflow-resume` comments that cited the missing
   work spec.
2. #967: the fix those comments now cite.
3. #954, #956, #957, #958, #962: the sibling PRs that prompted the
   design.
4. N2-delta §10 and §11: limits on resume and recovery that the claim
   FSM must respect.

## Checklist

- [x] Apache 2.0 header on both new files
- [x] No line numbers, no paths main lacks, no agent memory references
- [x] Each code reference checked on `github/main`
- [x] Status stated at the top: proposed, not scheduled
