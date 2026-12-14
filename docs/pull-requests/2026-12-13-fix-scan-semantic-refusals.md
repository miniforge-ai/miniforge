<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): scan --semantic refuses every rule its judge did not complete

## Overview

`scan --semantic` asks an LLM judge to check each behavioral rule. `judged-refusal` turned only a result
carrying a selection `:anomaly` into a refusal. A rule the judge timed out on or failed on printed a
line and read as clean. When judging threw, as with no LLM client, the pass printed "unavailable" and
returned no result for any rule, and when loading or selecting the rules threw it returned only the
standards' refusals. Each case let the scan pass with rules that were never judged.

This PR refuses each such rule, so the scan reports itself incomplete and exits 1, as it already does
for a rule whose files git cannot list.

## Motivation

A push security review asked whether `scan/semantic.clj` fails open. The trace confirmed it for the
three cases above. Per-file judge failures were already reported as violations
(`judge-failure-violation`); this covers the rule level. Split from the `pr review` standards fix (branch
`fix/pr-review-empty-standards`) to keep that PR under the line budget.

## Layer

Application: the `cli` base only. Base branch: `main`.

## Changes in Detail

1. `judged-refusal` refuses every result whose `:status` is not `:completed`, with the rule's id: a
   `:timeout` anomaly for a timeout, and an `:unavailable` anomaly giving the error otherwise. A
   selection `:anomaly` is kept, as before.
2. When judging throws, `judged` returns an error result per rule (`not-judged`), so each rule is
   refused.
3. When loading or selecting the rules throws, `run-semantic-analysis` adds a refusal of its own
   (`pass-refusal`, `:rule/id :semantic-pass`), since it may not know its rules.
4. `print-rule-result` prints only completed rules, so its timeout and error lines are gone.
5. Messages: `:scan/judge-timeout`, `:scan/judge-failed` and `:scan/semantic-not-run` added;
   `:scan/rule-timeout` and `:scan/rule-error` removed, as nothing else used them.

## Behavior Changes

`scan --semantic` with no LLM client, or with a judge that times out or fails on a rule, now exits 1
and names each rule not judged. Before, it printed a notice and passed. `--semantic` is opt-in, so a
plain `scan` is unchanged.

## Known Limits

1. A judge that completes but returns no finding for a rule it did not really check still passes; the
   judge's own result is trusted.
2. When rule loading throws, the refusal names the pass, not the rules, since they are not known.

## Testing Plan

`semantic_judge_test.clj`, with the judge and LLM client stubbed:

1. A rule that timed out is refused as `:timeout`, one that failed as `:unavailable` with its error,
   and a completed rule's findings are kept.
2. When the client cannot be created, every runnable rule is refused.
3. When loading the rules throws, the pass refuses itself.

`scan_test.clj`: the two tests that judged with no LLM client expected only the earlier refusals. They
now also expect the rules the judge never ran, and `scan --semantic` printing them.

### Results

`semantic-judge-test`, `scan-test` and `messages-test`: 26 tests, 241 assertions, 0 failures, 0 errors.

### Mutants

Each mutant was applied in memory and `semantic-judge-test` and `scan-test` were run (baseline: 23
tests, 235 assertions, all passing). Each was killed:

1. J1, a rule the judge timed out on not refused: 1 failure, 1 error.
2. J2, a rule the judge failed on not refused: 5 failures, 1 error.
3. J3, judging that throws refusing no rule: 4 failures.
4. J4, a pass that cannot load its rules not refused: 1 failure.

## Deployment Plan

None. Operators who run `scan --semantic` without an LLM client now get exit 1.

## Related Issues/PRs

1. Branch `fix/pr-review-empty-standards`: `pr review` and `scan` refuse standards that are missing or
   come from the PR.

## Checklist

- [x] Every rule the judge did not complete is refused with its id
- [x] Judging that throws refuses each rule; rule loading that throws refuses the pass
- [x] Messages go through the catalog
- [x] A test and a mutant for each check
