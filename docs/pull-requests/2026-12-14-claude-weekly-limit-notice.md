<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: the Claude CLI's weekly-limit notice reads as a rate limit

## Overview

The rate-limit matchers now recognise "You've hit your weekly limit". Each
one matched "hit your limit" only, so the notice the Claude CLI prints when
an account's weekly usage runs out read as an ordinary error.

## Motivation

Dogfood run 70 (n08-privacy-retention) hit the account's weekly limit. Each
later implementer call returned the notice in about a second:

```text
You've hit your weekly limit · resets Dec 13, 3pm (UTC)
implementer/llm-called {:success false, :tokens 0, ... :stop-reason "stop_sequence", :num-turns 1}
```

None of the limit matchers read it as a rate limit. The runner therefore
did not stop the run with its resumable rate-limit failure, and the DAG did
not try backend failover or pause. In run 70 the failed calls were also
promoted to successful implement rounds (finding 115, fixed by #2929).
After #2929, each such call ends the round as an ordinary implement error.
With that fix alone, the task would fail after its implement retries
rather than pause until the limit resets.

## How this PR was made

1. Searched the code for the limit wording. Nine patterns match the notice
   by "hit your limit" or "you've hit your limit", in six components.
2. Changed eight of them to allow one word between "your" and "limit":
   `hit your (?:\w+ )?limit`. The ninth is in `dag_resilience.clj` (see
   below). This also covers the existing "hit your usage limit"
   and "hit your rate limit" wordings, so `implement_result.clj` drops its
   `(usage |)` alternative. Any single word matches, such as "daily",
   rather than a fixed list: the CLI's wording has already changed once,
   and a missed notice costs a failed task where a false match costs a
   paused one.
3. Left the DAG's reset parsing unchanged. `parse-reset-instant` reads
   "resets 3pm" as the next 3pm, and does not match "resets Dec 13, 3pm".
   Teaching it to skip the date would read a reset days away as within a
   day, and the DAG would resume early. With no reset instant, the DAG tries
   backend failover and otherwise pauses, which is right for a weekly
   limit. A test pins this.
4. Added the notice to each matcher's tests and ran them against main's
   patterns: 8 failures, as expected. The reset-instant assertion passes
   on main too: it pins behaviour this PR keeps.

## Changes in Detail

### Patterns

1. `llm/.../cli_output.clj` `rate-limited?`: reads a short CLI answer as a
   limit notice.
2. `patterns/core.clj` `rate-limit`.
3. `phase_software_factory/verify.clj` `verify-rate-limit-pattern`.
4. `phase_software_factory/implement_result.clj`: implement's rate-limit
   pattern.
5. `workflow/dag_task_execution.clj` `extract-sub-workflow-error`: picks a
   failed task's rate-limit message ahead of its other errors.
6. `workflow/runner_phase_step.clj` `inline-rate-limit-pattern`.
7. `agent-runtime` and `failure-classifier`
   `resources/error-patterns/external.edn`, `:provider-rate-limit`. The
   runner and the DAG read the agent-runtime copy through
   `dag-resilience/rate-limit-in-text?`.

### Tests

1. `llm`: a `claude-weekly-limit` fixture message and a `rate-limited?`
   assertion.
2. `patterns`, `implement_test`, `verify_failure_modes_test`,
   `runner_iteration_test`: the notice alongside the existing limit
   wordings.
3. `dag_resilience_failover_test`: the notice reads as a rate limit, has no
   reset instant, and is the message the DAG takes from a failed task.
4. `failure-classifier`: a new `external_patterns_test` namespace checks
   that both CLI limit notices are attributed to a provider rate limit.
   The existing `classifier_test` is not a stratum-lint fixed point on
   main, so adding the case there would have pulled the lint fixer's
   rewrite of the whole file into this PR.

## What this does not change

`dag_resilience.clj` keeps its fallback pattern list, used only when the
agent-runtime pattern table holds no rate-limit patterns. That file uses 4
layers on main (stratum-lint SL003), and the pre-commit hook rejects any
commit that touches it, so the fallback still lacks the weekly wording.

The nine copies of the limit wording remain separate. Consolidating them is
a larger change than this fix.

## Testing Plan

1. 13 test namespaces across `llm`, `patterns`, `phase-software-factory`,
   `workflow`, `failure-classifier` and `agent-runtime`: 276 tests, 1247
   assertions, 0 failures.
2. The same tests against main's patterns: 8 failures in 7 test
   namespaces, as expected.
3. clj-kondo and stratum-lint on the changed files: clean. Each changed
   file is unchanged by `stratum-lint --fix`.

## Deployment Plan

Merges to main. The next run built from main uses it. No configuration
change.

## Related Issues/PRs

1. #2929: a failed implementer call is not promoted with earlier rounds'
   files.
2. #2806: the DAG keeps verify's rate-limit judgement.

## Checklist

1. [x] Tests added and passing.
2. [x] New tests fail on main's patterns.
3. [x] PR doc added.
