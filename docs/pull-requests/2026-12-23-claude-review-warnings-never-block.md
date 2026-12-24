<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): warnings never block a review

## Overview

Only a `:blocking` issue blocks a review. A review whose decision is
`:changes-requested` or `:rejected` becomes `:conditionally-approved`, which
the review-approved gate passes, when all of these hold:

- it lists at least one in-scope issue, and every one is a `:warning` or
  `:nit` (findings the scope filter moves to out-of-scope observations do
  not count, as on main);
- no deterministic gate reports a blocking issue, and the review names no
  blocker string in `:review/blocking-issues`;
- every reviewer session gave a ReviewArtifact decision.

Such a review gets no enumeration retry: the reviewer has already graded
every issue. Every other rejection is handled as on main. A rejection that
lists no issue at all still gets the enumeration retry, and stands if the
retry names no blocker either. The reviewer prompt's decision rules now say
the same thing, and tell a reviewer that wants a warning fixed to grade it
`:blocking`.

## Motivation

The reviewer prompt contradicted itself. Its Severity Levels section says a
`:warning` "should be fixed but not a blocker", while its Decision Rules said
`:changes-requested` "has blocking or multiple warning issues". The
enumeration-retry template calls a rejection with no `:blocking` issue
malformed and asks the reviewer to approve if it finds no real blocker. But
when the retry also came back without a blocker, the code kept the original
rejection, so the review-approved gate failed on a verdict the validator had
already called malformed.

In a miniforge dogfood run, a task's final review returned
`:changes-requested` with three warnings and no blocker, and the task ended
at its redirect limit on it. Other runs approved reviews with only warnings,
so the outcome depended on which rule the reviewer followed.

An earlier head of this PR made the downgrade after the enumeration retry.
Each way a retry can end then needed its own guard so that a blocker it
reported was not lost: a blocker named only as a string, a structured
blocker in a review with no decision, a retry that failed, and split
sessions whose results the combiner merges. Deciding on the review the
reviewer gave needs none of those guards, because the retry never runs for
it.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/src/ai/miniforge/agent/reviewer/llm_response.clj` | New `warnings-only-rejection?`: a rejection that lists at least one issue, none `:blocking`, with no gate blocker or blocker string, and a ReviewArtifact decision from every session |
| `components/agent/src/ai/miniforge/agent/reviewer.clj` | `warnings-only?` is decided on the first review, before the enumeration retry. When it holds, the retry does not run and the decision is `:conditionally-approved`; otherwise the decision is the LLM's, as on main. `gate-overrode-llm?` compares against that decision, so a downgrade is not logged as a gate override; `:reviewer/review-complete` logs `:supported-decision` beside `:llm-decision` |
| `components/agent/src/ai/miniforge/agent/reviewer/combine.clj` | A merged split review keeps every session's `:review/blocking-issues` strings, and the merged result's `:session-decisions` holds each session's own decision, which the merged review's strongest decision hides |
| `components/agent/resources/prompts/reviewer.edn` | Decision Rules: blocking issues only; `:conditionally-approved` listed; warnings and nits never block |
| `components/agent/test/ai/miniforge/agent/reviewer/llm_response_test.clj` | `warnings-only-rejection?` cases: warnings and nits only; no issue; a `:blocking` issue, gate blocker or blocker string; an approval; a session with no valid decision |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | The reviewer prompt says only `:blocking` issues block and no longer lets several warnings justify `:changes-requested` |
| `components/agent/test/ai/miniforge/agent/reviewer_test.clj` | A warnings-only rejection ends as a conditional approval that keeps its warning, after one call. A rejection that also names a blocker string, and two responses with no decision, keep the rejection. A merged split review keeps each session's blocker strings and decisions |

Behaviour change from main: a warnings-only rejection used to get the
enumeration retry and kept its rejection when the retry named no blocker.
It now passes as a conditional approval, one reviewer call sooner. Strict
mode is unchanged: it turns gate warnings into blocking issues, and a gate
blocker keeps the rejection.

## Testing Plan

- `reviewer/llm_response_test.clj`, `reviewer_test.clj`, `prompts_test.clj`
  and `usage_unavailable_marker_test.clj` pass: 80 tests, 387 assertions.
- With `reviewer.clj` and `combine.clj` reset to main, the warnings-only
  test and both split-review tests in `reviewer_test.clj` fail; the two
  tests that keep a rejection pass there too, as they should.
- The whole agent component suite, run without the root file-read
  override: 749 tests, 3834 assertions, no failures.
- clj-kondo and stratum-lint pass on the changed files.

## Deployment Plan

None. The change takes effect on the next review.

## Related Issues/PRs

- The enumeration retry and `well-formed-recovery?` this builds on are
  unchanged.

## Checklist

- [x] Decision follows severity alone
- [x] Prompt and code agree
- [x] Tests cover the downgrade and the cases that keep a rejection
