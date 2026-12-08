<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): trim landed work from blocker and high specs

## Overview

Checked every acceptance criterion of the blocker- and high-tier specs in
`work/QUEUE.md` against main, by function and namespace name. One spec is
done and moves to `work/done/`. Seven partly done specs drop their landed
tasks: an "Already on main — do not re-implement" header lists what exists,
and the description, acceptance criteria and scope keep only what remains.
Twelve specs are not started; only one `:blocked-by` entry changes among
them. The six specs the Mac dogfood loop owns
(`workflow-phase-checkpoint-and-resume`, `workflow-resume-*`,
`worktree-persistence-scratch-branch`) are unchanged.

## Motivation

agents.md: "Remove completed tasks." A spec that still describes landed work
sends an agent to re-implement it. Two blocker specs
(`agent-stream-watchdog-and-resume`, `plan-from-agent-dag-wiring`) looked
done from dogfood runs; both turned out partly done, with the remaining
work invisible behind the landed parts.

## Changes in Detail

### Verdicts

| Spec | Verdict | What remains |
|---|---|---|
| `release-opens-real-pr` | Done | Nothing. Moved to `work/done/`. |
| `plan-from-agent-dag-wiring` | Partly | Plan-time schema validation; plan-time rejection of cycles; an end-to-end activation test |
| `agent-stream-watchdog-and-resume` | Partly | Session id captured before the first tool call; resume after a watchdog kill; failover after a second stall of either kind (watchdog kill or `:stream-idle` timeout) |
| `planner-convergence-and-artifact-submission` | Partly | Cached `web_fetch`/`web_search`; all four diagnostics on the planner result; stop reason in `events show`; plan.edn tests |
| `policy-gate-compiler` | Partly | `:lint`/`:format` capabilities bound to clj-kondo/cljfmt; capability rules in the pack |
| `tui-phase-loader-classpath` | Partly | Optional phase namespaces reported as skipped; load-failure tests |
| `n07-opsv-governed-actuation` | Partly | Production host for PR emission and run control; direct apply, rollback, postconditions |
| `ariadne-run-identity-threading` | Partly | Task-scope propagation; one-resolution test; agent-instance principal at agent spawn |
| `phase-transition-graph-validator` | Partly, not edited | See "Not edited" |
| 12 others | Not started | Unchanged, except one `:blocked-by` (below) |

Not started: `multi-backend-cli-parity`, `dogfood-handoff-redirect-loop`,
`pedestal-interceptor-chain`, `spec-kanban-thrown-run`,
`tech-registry-doctor-repo-scoped-bootstrap`,
`workflow-dependency-declarations`, `phase-boundary-contracts`,
`n07-opsv-agent-budgets`, `n07-opsv-cli-tui-drift`,
`ariadne-attested-contracts`, `ariadne-owned-records`,
`ariadne-engagement`.

### Evidence for the done spec

`release-opens-real-pr`: `release-publish/publish-prepared` with
`create-pr-option` and `publish-when-allowed`;
`metadata/generate-release-metadata` falls back without an LLM;
`release-branch-name` yields `mf/...` branches. Tests:
`release_publish_test`, `release_test/release-includes-pr-info-test`,
`sandbox_test/create-pr-unconfirmed-is-failure-test`,
`release_retry_test/second-release-of-a-run-reuses-branch-and-pr-test` and
`closed-pr-is-not-replaced-test`. The dogfood criterion is met by PRs the
release phase opened itself: 65 `mf/` PRs carry its `generated-by:
miniforge` front matter, for example miniforge-ai/miniforge#1227
(2026-06-17, dogfood spec `dogfood-monitor-retest`), after the spec was
written on 2026-05-26. A later regression made release fail to open
miniforge-ai/miniforge#2553, which was opened by hand;
miniforge-ai/miniforge#2471 fixed it (`gh pr create --head`) with tests.
No `mf/` PR has been opened since that fix. No spec lists this spec in
`:blocked-by`.

### Gaps found while checking

- DAG: `planner/validate-plan` (malli `Plan` schema, unknown deps,
  self-dependencies) is wired only as the planner's `:validate-fn`, which
  `agent/invoke` does not run, so `plan-from-agent` never calls it. Plan
  time checks only that tasks exist and dependency ids are known, so a task
  with no description or a self-dependency reaches the DAG. A cycle of two
  or more tasks passes too. `workflow.dag-plan/traverse-levels` detects
  it, but only `estimate-parallel-speedup` and `parallelizable-plan?` reach
  it, and they read a cycle as "not parallelizable". `try-dag-execution`
  activates the DAG and the run fails late with an unreached count.
- Watchdog: `self-healing.stream-recovery/evaluate-stall-recovery` and
  `execute-resume!` are tested but have no production caller. The
  implementer writes its session checkpoint only after the LLM call
  returns, so a killed turn's session id is lost. The llm client's 420 s
  idle timeout fires before the 480 s watchdog, so most stalls end as a
  `:stream-idle` backend timeout. That error response carries the session
  id, so the same-backend retry already resumes it, but it never fails
  over. The spec's failover covers both stall kinds.
- `resources/config/default-user-config.edn` sets
  `:agent/stream-gap-threshold-ms 90000` under `:self-healing`, below the
  llm client's 420 s line timeout. Nothing reads that block on the phase
  context today, so the watchdog runs at its 480 s default. Wiring the
  block in without raising that value would kill legitimate silent turns.
  The watchdog spec now says so and has that file in scope.
- OPSV: `cli.workflow-runner.control/register-opsv-run-control!` has no
  caller, and nothing in production supplies `:opsv/pr-execution`.
  `phase-opsv.actuation-decision/input` hard-codes apply capability,
  rollback verification and postconditions to false.
- Planner: `recover-submitted-plan` re-prompts a planner that wrote no
  plan, beside a spec constraint that says "no re-prompting". The trimmed
  spec records it and leaves the decision out of scope.

### Other edits

- Tier changes, where the blocker rationale is resolved on main:
  `plan-from-agent-dag-wiring` blocker → high; `planner-convergence-and-artifact-submission`
  blocker → high; `tui-phase-loader-classpath` high → medium. Each spec's
  `:rationale` states the new reason.
- `workflow-dependency-declarations`: `:blocked-by` drops
  `plan-from-agent-dag-wiring` (DAG activation landed), so it shows as ready.
- Stale scope paths fixed: `components/workflow-runner/src` (does not
  exist) in the planner spec; `components/opsv-adapter-kubernetes/**` (does
  not exist) in the OPSV spec, replaced by `phase-opsv`,
  `kubernetes-target` and the CLI workflow-runner control; the TUI spec
  scopes the phase namespace list instead of `bases/tui/src`.
- `work/themes.edn`: the `:dag-orchestration` and `:polylith-compliance`
  descriptions state current state instead of "never fires" and the fixed
  summary mismatch. The `:dogfood-resilience` completion criterion
  "watchdog detects a stalled LLM stream within 90s" dates from the 90 s
  watchdog default; the watchdog now defaults to 480 s on purpose, as the
  backstop behind the llm client's 420 s stream idle timeout. The
  criterion now names the idle timeout as the detector and the watchdog as
  its backstop.
- `work/QUEUE.md` regenerated with `bb work:queue`.

### Not edited

`phase-transition-graph-validator` is partly met by a different design:
`workflow.state-validation/validate` (via `fsm/validate-execution-machine`)
reports unresolved references and unreachable phases and states, and the
workflow loader refuses a workflow that fails it
(`validator/validate-workflow` returns an `:invalid-input` anomaly).
Back-edge bounds, budget
paths, `build-transition-graph` and `bb phases:validate` do not exist. The
spec still names `workflow/fsm.clj redirect-event / redirect-transition`,
which no longer exist. Whether to extend `state-validation` or build the
spec's separate API is a design choice for the operator, so the spec is
unchanged.

## Testing Plan

No test changes: this PR edits work specs, themes and the generated queue
only, with no production code. Checks run:

- Every edited `.spec.edn` and `themes.edn` parses as EDN, has every field
  `work-spec-authoring` requires, names an existing theme, has a normative
  anchor, and has scope paths that exist.
- Every function and namespace named in an "Already on main" header or a
  description was checked against the code, including each "no caller"
  claim.
- `bb work:queue` places each spec at its tier and theme.
- `bb pre-commit` on each commit.

## Deployment Plan

None. Agents pick up the trimmed specs from main.

## Related Issues/PRs

- Base: main at 9cd8ccf.
- `docs/pull-requests/plan-from-agent-dag-wiring.md`: the PR that landed
  DAG activation for LLM plans.

## Checklist

- [x] Each acceptance criterion checked against main by name
- [x] Mac-loop specs untouched
- [x] Done spec moved with `git mv`, references checked
- [x] Queue regenerated
- [x] Adversarial review and pinned-standards check
