<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the review retry runs in a read-only session on its own clock

## Overview

When a review rejects a change but lists no blocking finding, the reviewer asks once more for a review that lists its
blockers. That retry now runs the way the review does: through `invoke-reviewer-sessions`, in a read-only session per
split system, with the reviewer's tools. It gets its own progress monitor, so it no longer gets only the time the
review left over. Its §7.7.2 answers are kept in the result beside the review's.

Base branch: `main`.

## Motivation

The retry called `llm/chat` directly, outside `with-readonly-session`. It had no `context_grep` and no other reviewer
tool, so it could not check a claim against the repository. Some review items ask the reviewer to search the code:
"A read with no writer" (#3604) and "A second copy of a decision" (#3641). The retry could not apply them.

The retry also shared the review's progress monitor. The reviewer builds one monitor per review, and its
`:max-total-ms` clock starts when the monitor is built. A retry after a long review started with little of its
1200 s left.

The reviewer session logs on the dogfood box hold 26 retries. All 26 ran without tools. Five got no reply, and each
of those five started late on the shared clock.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/src/ai/miniforge/agent/reviewer.clj` | `recover-review-enumeration-across-sessions` calls `invoke-reviewer-sessions` with a fresh monitor, the review's budget and `:prompt/enumeration-retry-max-turns`. `invoke-enumeration-retry-session` is deleted. New `merge-retry-record` merges the retry's spend and answers into the result. |
| `components/agent/src/ai/miniforge/agent/reviewer/session.clj` | New `answer-record`: one §7.7.2 answer record over several sessions, used for the split review and for the retry. |
| `components/agent/src/ai/miniforge/agent/reviewer/prompts.clj` | `default-enumeration-retry-max-turns` moves here from `llm_response.clj`. |
| `components/agent/src/ai/miniforge/agent/reviewer/llm_response.clj` | `recover-review-enumeration` is deleted; nothing calls it now. The validator functions stay. |
| `components/agent/src/ai/miniforge/agent/reviewer/combine.clj` | Comment on a refused split no longer says the retry runs outside a session. |
| `components/agent/resources/prompts/reviewer.edn` | Monitor comment says the retry builds its own monitor. |
| `components/agent/test/ai/miniforge/agent/reviewer_test.clj` | New test: the retry opens its own read-only session, gets the reviewer's disallowed tools and a monitor that is not the review's, with the full time budget. A second new test gives each session its own §7.7.2 answer record: the review's and the retry's answers join in order, and a torn retry log is kept when the retry gives no usable review. |
| `components/agent/test/ai/miniforge/agent/reviewer/llm_response_test.clj` | The three `recover-review-enumeration` tests become pure tests of `only-well-formed`. |
| `components/agent/test/ai/miniforge/agent/usage_unavailable_marker_test.clj` | The split-retry spend test calls the new arity. |

- The review's split sessions still share one monitor. Only the retry gets a new one.
- A review that needs the retry can now take up to two monitor ceilings. No outer limit on the review phase was found.
- The retry is now capped at the review's `budget-usd`. Before, it had no budget cap.
- A retry cut at its turn limit leaves the first rejection standing, as before. A refused retry session does the same.
- The retry now has the review's read-only tools, and its tool calls count against its 6 turns.
- The answer record is merged only when the retry ran, so a review without one returns the same keys as before.

## Testing Plan

- `reviewer-test`, `llm-response-test`, `usage-unavailable-marker-test` and both `prompts-test` namespaces pass:
  102 tests, 513 assertions, 0 failures.
- The new reviewer test fails on main: there, the retry opens no session and shares the review's monitor.
- With the retry's answer record left out of `merge-retry-record`, the answer test fails one assertion in each case.
  The retry's answer is missing, and the torn log reads `:recorded`.
- clj-kondo reports no errors or warnings on the changed files. cljfmt and stratum-lint are clean.
- The pre-commit hook passed for the commit.

## Deployment Plan

None. The change takes effect on the next run.

## Related Issues/PRs

- Copilot found the missing tools on #3641, which adds a review item the retry could not apply.
- #3604 added "A read with no writer", which also needs `context_grep`.

## Checklist

- [x] The new test fails without the change and passes with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
