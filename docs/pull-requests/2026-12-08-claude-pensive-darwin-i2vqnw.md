<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(implement): bound implement retries by the phase budget, and retry infra timeouts

## Overview

Two implement-phase retry defects, traced while reviewing
[#2661](https://github.com/miniforge-ai/miniforge/pull/2661):

1. The implement iteration budget never bound. The workflow clears the
   `[:phase ...]` map before every attempt (`begin-phase-attempt`), and
   `enter-implement` did not restore `[:phase :iterations]` or
   `:last-error`, so every attempt was iteration 1. Only the runner's
   `max-consecutive-phase-retries` (3) stopped repeated retriable errors,
   with its generic `:phase-retries-exhausted` anomaly instead of the
   error's verdict.
2. The network-drop and backend-timeout retry arms were mostly unreachable.
   The curator ran on these error results: with partial files on disk it
   promoted them as a degraded handoff, and with none it ended the phase on
   the terminal `:implement/empty-diff`. Gate validation then denied
   promoted partial work, and `gate-failed?` sat ahead of both arms.

Now implement carries the attempt count across retries, its budget (3)
governs repeated retriable errors and ends the run with the error's
verdict, and a network drop or backend timeout is retried without curation,
ahead of a gate denial.

## Motivation

A network drop or backend timeout with budget left must be retried, not
promoted, not ended as an empty diff, and not failed on a gate denial of
the partial work the cut turn left. Repeated retriable errors must stop at
one documented cap with their own verdict, so an operator sees
`:implement/network-dropped` or `:implement/backend-timeout`, not a generic
runner anomaly.

Confirmed before the fix by the integration test below, which drives the
real implement phase through `run-pipeline`: on main it fails 14 of its 30
assertions (empty diff after one attempt with no files on disk; degraded
promotion, then the runner's cap, with partial files).

## Changes in Detail

- `phase_software_factory/implement_context.clj`: `with-prior-retry-state`
  restores `:iterations` and `:last-error` from
  `[:execution/phase-results :implement]` when the prior attempt ended
  `:retrying`. `leave-implement` already stores the next attempt's number
  there.
- `phase_software_factory/implement.clj`:
  - `enter-implement` calls `with-prior-retry-state` before building the
    task.
  - `build-implement-task` treats `[:phase :iterations]` as the 1-based
    attempt number: the `:task/prior-attempts` retry section appears from
    attempt 2 and carries that number (it counted one ahead).
  - `enter-implement` skips the curator when
    `implement-result/infra-timeout-in-result?` holds, as it does for a cut
    turn, and keeps the implementer's error.
  - `leave-implement` retries a network drop or backend timeout ahead of
    `gate-failed?` through `determine-phase-status`; a rate limit keeps its
    own arm. The two later arms are removed (now unreachable).
- `phase_software_factory/implement_result.clj`: `infra-timeout-in-result?`,
  an error result (`response/error?`) carrying a network drop or a
  stream-idle, stagnation or hard-limit timeout. `rate-limit-pattern`
  matches 429 and 503 only as whole numbers.
- `phase/defaults.edn`: implement `:budget :iterations` 8 → 3, the runner's
  `max-consecutive-phase-retries`. A larger budget never binds: the runner
  aborts before a fourth consecutive attempt.
- `workflow/standard_guards_and_actions.clj`: `phase-retried-verdicts`
  (`:implement/network-dropped`, `:implement/backend-timeout`);
  `verdict-infra-retriable?` excludes them. Implement gives them only at its
  budget, after retrying in place; an FSM infra retry would run implement a
  fourth time and hit the runner's cap. They stay `:infrastructure` in
  `verdict-class`.

### Behaviour change

- The implement phase fails at its budget of 3 attempts, with its own
  verdict, for every retriable error (network drop, backend timeout, stall,
  cut turn, plain agent error). Before, every attempt was attempt 1.
- The retry section reaches the implementer on attempts 2 and 3, with the
  prior error and the retry instruction.
- Retry backoff grows with the attempt: 2s, then 4s (was 2s every time).
- A retry that completes records `:repair-cycles` above 0 and calls
  `capture-repair-learning!`, which no-ops at one iteration.
- `:implement/network-dropped` and `:implement/backend-timeout` end the run;
  the FSM no longer retries them on its infra budget.
- A network drop or backend timeout is never curated, so its partial files
  are not promoted. A fast one with no files on disk was routed as
  `:implement/rate-limited` (`suspicious-short-termination?` read the
  curator's no-files code); it is now retried as a drop.
- A gate denial of any other result stays terminal.
- A 429 or 503 reads as a rate limit only as a whole number. A timeout
  whose message held those digits in its elapsed time
  (`elapsed: 360429ms`) failed at once as `:implement/rate-limited`; it is
  now retried.
- A resumed run whose implement result is `:retrying` continues that count.
- A failure result outside the `:status :error` shape (a thrown
  exception's, or the legacy `:status :failed`) that carries a timeout
  marker is not curated either. `leave-implement` fails it at once, as it
  fails any such result: its retry arms read only `:status :error`.

### Layering

Two components, one concern. The phase-software-factory changes make the
budget bind and the arms reachable; the workflow guard change lets the
verdict they produce end the run. Without the guard change, the FSM would
retry the verdict once and the runner's cap would replace it.

### Out of scope

- The implementer's own container promotion of a stream-idle or stagnation
  timeout's files (`agent/implementer.clj`) is unchanged; this PR covers the
  error results the implementer returns.
- A stall or cut turn at the budget gives `:repair-requested` (or
  `:exhausted` without `:on-fail`). With `:on-fail :implement` the redirect
  runs implement again, and the runner's cap ends the run.
- A thrown timeout fails at once rather than retrying; `handle-error` does
  not carry the attempt count.
- Retries followed by a rate limit can still reach the runner's cap.

## Testing Plan

- `ai.miniforge.phase-software-factory.implement-retry-test` (unit):
  attempt numbering, `with-prior-retry-state`, the count carried through
  enter and leave to `:failed` at the budget, `infra-timeout-in-result?`,
  each timeout type with partial files and with none retried uncurated, a
  rate-limited drop failing at once, a timeout whose elapsed time holds 429
  or 503 retried, and gate-denied timeouts retried within budget and failed
  with their verdict at it. Timeout fixtures carry the llm client's
  `format-timeout-error` message.
- `ai.miniforge.phase-software-factory.implement-retry-integration-test`
  (`projects/miniforge`, `bb test:integration`): a network drop and a
  stream-idle timeout on every attempt, with no files and with a partial
  rename the `:stale-references` gate denies, through `run-pipeline` with
  the real curator, gates, leave and FSM. Each ends after three attempts on
  its verdict, nothing promoted, without `:phase-retries-exhausted`. Fails
  14 assertions against main's source.
- `ai.miniforge.workflow.fsm-test`, `standard-guards-and-actions-test`: the
  two verdicts go terminal with no infra retry.
- `bb pre-commit` on every commit. Environment-only failures in this
  container, also on main: release tests with non-ASCII file names, and
  `run-owner-lock-test`'s unreadable-directory case (running as root).

## Deployment Plan

No deployment step. Takes effect on the next run.

## Related Issues/PRs

- Base: main at fb266cc. Depends on nothing.
- Found reviewing [#2661](https://github.com/miniforge-ai/miniforge/pull/2661).

## Checklist

- [x] Regression tests reproduce both defects on main
- [x] Adversarial review and pinned-standards check
