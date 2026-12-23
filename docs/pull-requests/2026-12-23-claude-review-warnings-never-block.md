<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): warnings never block a review

## Overview

Only a `:blocking` issue blocks a review. A reviewer decision of
`:changes-requested` or `:rejected` that names no `:blocking` issue, with no
deterministic gate blocking and no blocker string in the review's own
`:review/blocking-issues`, becomes `:conditionally-approved`, which the
review-approved gate passes. The reviewer prompt's decision rules now say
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

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/src/ai/miniforge/agent/reviewer/llm_response.clj` | New `supported-decision`: a rejection that `enumeration-retry?` calls malformed becomes `:conditionally-approved`; any other decision is returned unchanged |
| `components/agent/src/ai/miniforge/agent/reviewer.clj` | The final decision starts from `supported-decision` instead of the raw LLM decision. The blockers it checks besides `:review/issues` are the gates' blocking issues and the review's own `:review/blocking-issues` strings, so a timed-out reviewer whose timeout text sits there keeps its rejection when a gate fails and the timeout path does not apply. `gate-overrode-llm?` compares against `supported-decision`, so a downgrade is not logged as a gate override; `:reviewer/review-complete` logs `:supported-decision` beside `:llm-decision` |
| `components/agent/resources/prompts/reviewer.edn` | Decision Rules: blocking issues only; `:conditionally-approved` listed; warnings and nits never block |
| `components/agent/test/ai/miniforge/agent/reviewer/llm_response_test.clj` | `supported-decision` cases |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | The reviewer prompt says only `:blocking` issues block and no longer lets several warnings justify `:changes-requested` |
| `components/agent/test/ai/miniforge/agent/reviewer_test.clj` | A warnings-only rejection, retried without a blocker, ends as a conditional approval that keeps its warning |
| `components/agent/test/ai/miniforge/agent/usage_unavailable_marker_test.clj` | The spend test's empty rejection, asked for again and still empty, now ends `:conditionally-approved`; the spend it checks is unchanged |

The enumeration retry still runs first, so a reviewer that meant to block but
forgot to grade the issue `:blocking` gets one turn to say so. Strict mode is
unchanged: it turns gate warnings into blocking issues, and a gate blocker
stops the downgrade.

## Testing Plan

- `reviewer/llm_response_test.clj`, `reviewer_test.clj` and `prompts_test.clj`
  pass, including the new tests.
  `test-reviewer-timeout-only-shape-does-not-hide-real-gate-failures` (a
  timed-out review with a failing non-blocking gate) still ends `:rejected`;
  it failed before the review's own blocker strings were counted.
- The whole agent component suite: 745 tests, 3816 assertions. The only
  failures are the four role-file tests that fail on main when run as root.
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
