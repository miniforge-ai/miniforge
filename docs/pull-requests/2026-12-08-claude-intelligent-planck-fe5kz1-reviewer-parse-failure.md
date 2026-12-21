<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: an unparseable reviewer response fails the reviewer, not the work

## Overview

When the reviewer's LLM output cannot be parsed into a review, also after
its one enumeration retry, the reviewer now returns an error result with
code `:reviewer/parse-failed` and no review. The review phase reads that
as `:review/reviewer-failed`. Before, the reviewer synthesized a
`:rejected` review whose only blocking issue was the parse-failure
message, and the review loop ended `:exhausted`.

## Motivation

A Linux dogfood run of `n04-kubernetes-diff-parsing` ended `:exhausted`
because the reviewer's output never parsed. `:exhausted` is in
`work-terminal-verdicts`: it says the work ran out of repair budget. It
was not the work. The reviewer produced no review, and an implement cycle
cannot fix that. `:review/reviewer-failed` is in `infrastructure-verdicts`
in `standard_guards_and_actions.clj`, beside `:review/backend-timeout`, so
`verdict-infra-retriable?` retries the review phase against the
infra-retry budget. A context overflow already ends this way.

## Changes in Detail

1. The verdict logic stays in one place. `review_convergence/reviewer-failed?`
   already maps "error result, no review decision" to
   `:review/reviewer-failed`. The reviewer's backend-timeout and
   context-overflow exits already return that shape. Parse failure becomes a
   third exit of the same shape; the review phase is unchanged.
2. `reviewer/artifact.clj`:
   1. `no-verdict-error-result` builds what the exits shared by hand: the
      phase-completed telemetry with an error code, the error response, and
      the gate-outcome metrics. `timeout-only-error-result` and
      `context-overflow-error-result` call it (commit 1, no behavior change
      for any input the reviewer passes; see Testing Plan).
   2. `parse-failure-error-result`: warn log `:reviewer/parse-failed`, then
      `no-verdict-error-result` with code `:reviewer/parse-failed`, the
      parse-failure message, and the tokens and cost spent.
3. `reviewer.clj`, `create-reviewer`:
   1. A parse failure still seeds `:rejected` with no findings, so the
      enumeration validator re-asks once. A recovered review is used as
      before.
   2. New exit arm after the backend timeout: a parse failure that survives
      the retry takes `parse-failure-error-result`. The retry survives the
      failure when it yields no usable review: one that does not parse, or
      one `well-formed-recovery?` discards because it still rejects without
      enumerating a blocking finding.
   3. Removed, now unreachable: the append of the parse-failure message to
      the blocking issues, and the `:llm-parse-failed?` field of the
      `:reviewer/review-complete` log, which is always false on that
      branch now. Nothing in the repository reads that field.
   4. Also removed from the same expression: the append of the timeout
      message to the blocking issues. It was already unreachable:
      `timeout-only-review?` is true only when `backend-timeout?` is, and
      that takes the timeout exit before the review is returned.

Behavior that changes with it, all through the same exit:

1. The parse-failure message covers three cases (`review-failure-message`):
   unparseable content, no content with an LLM error message, and no
   content at all. A non-timeout LLM call failure therefore also ends as
   `:review/reviewer-failed`, with the LLM's own error message.
2. When gates report blocking issues and the LLM output does not parse,
   the enumeration retry does not run (unchanged: it requires no gate
   blockers) and the result is now the reviewer failure, not a rejection.
   The gate outcome stays in `:metrics`, as on the timeout exit.
3. Split reviewer sessions: any session that fails to parse fails the
   combined result, so it takes the same exit.

## Testing Plan

Tests that fail on the old behavior:

1. `reviewer_test/test-reviewer-unparseable-llm-output-is-agent-error`
   (replaces `test-reviewer-rejects-unparseable-llm-output`): two LLM calls
   (first call and one enumeration retry), an `:error` result with no
   `:output`, code `:reviewer/parse-failed`, the parse-failure message, the
   phase-completed telemetry's error code, and the token count.
2. `review_reviewer_failure_test/unparseable-review-is-a-reviewer-failure-test`
   drives the real reviewer through `agent/create-reviewer` and
   `agent/invoke` with `llm/mock-client` returning two non-review outputs,
   then `compute-review-decision`. Before: verdict `:exhausted`, decision
   `:rejected`. After: `:review/reviewer-failed`, no decision.
3. `reviewer_test/test-reviewer-unenumerated-enumeration-retry-is-agent-error`:
   unparseable output, then a retry that parses but rejects with no
   findings. Before: a `:success` result with a `:rejected` review. After:
   the `:reviewer/parse-failed` error result.

Guard: `reviewer_test/test-reviewer-parseable-enumeration-retry-is-the-review`
pins that a parseable retry still yields the retried review.

Commit 1 neutrality: the old and new `timeout-only-error-result` and
`context-overflow-error-result` were run side by side over 16 input
combinations (LLM error data present or not, cost present or not, parsed
review present or not, usage flags present or not). Results and telemetry
match except when an overflow input carries `:usage-unavailable?` or
`:cost-unavailable?`, which the reviewer's overflow input never does: no
LLM call happens on that path.

Suites: the agent component tests and the phase-software-factory `review*`
tests pass.

## Deployment Plan

None. Run logs gain a `:reviewer/parse-failed` warn event and lose the
`:llm-parse-failed?` field of `:reviewer/review-complete`.

## Known gaps

1. The enumeration retry's tokens and cost are not added to the result's
   `:metrics`. That predates this change.
2. The `:reviewer/review-complete` log still carries `:timeout-only-review?`
   and `:backend-adaptive-timeout?`, which are always false on that branch.
   That predates this change.
3. The `reviewer-failed?` docstring lists example causes and does not name
   a parse failure. `review_convergence.clj` is over the stratum budget, so
   it is not edited here.

## Related Issues/PRs

Step 2 of 2. Step 1 split `reviewer.clj` so this change could be committed.

## Checklist

- [x] Verdict logic in one place (`reviewer-failed?`, unchanged)
- [x] Tests that fail on the old behavior
- [x] Dead code removed
- [x] Tests pass
