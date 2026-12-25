<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): an unfinished check's name is not read as a rate limit

**Branch:** `fix/unfinished-check-not-rate-limit`
**Base:** `fix/lint-gate-unfinished`

## Overview

When a linter never finishes, implement's error names it. The task graph scans a
failed task's error for rate-limit wording, so a linter with "rate-limit" or
"429" in its name or command would send the task to rate-limit recovery. That
error is no longer scanned.

## Motivation

[miniforge-ai/miniforge#3356](https://github.com/miniforge-ai/miniforge/pull/3356)
ends implement with `:implement/check-unfinished` when only an unfinished check
denied it, and makes the reason the phase's error. An example is "The
repository's rate-limit check (…) did not finish within 180000 ms and was
stopped." The task graph would answer that by switching the model backend or
pausing the run for a limit that nobody hit. Copilot's review of that pull request
asked about this.

Verify did not have the fault. Its error says that verify judged it no rate limit,
and the runner and the task graph respect that. Implement's error says so too, but
they ignore it, because implement's own matcher misses wordings that theirs read.

## Changes in Detail

1. `runner-failure-source/judged-otherwise?` replaces `verify-judged-otherwise?`.
   It also takes implement's `:implement/check-unfinished` verdict as a judgement
   that the error is no rate limit. Implement's other errors are read as before.
2. `verify-judged-no-rate-limit?` is now `judged-no-rate-limit?`, since it no
   longer speaks for verify alone. It carries the judgement to the task graph.

## Testing Plan

1. A task that failed on such an error carries the judgement in its result.
2. A one-task plan with that result fails, and does not pause for a rate limit.
3. The existing tests still hold: implement's other errors are read for rate
   limits, and verify's judgement is kept. A new one checks that a phase's
   judgement is not attached to another phase's error.
4. The three test namespaces pass under Babashka. CI runs them on the JVM.
5. Seven deliberate breakages of the changed code each fail a test.
6. stratum-lint and clj-kondo are clean on every changed Clojure file.

## Deployment Plan

Merge after the pull request it is based on. There is nothing to migrate.

## Related Issues/PRs

1. [miniforge-ai/miniforge#3356](https://github.com/miniforge-ai/miniforge/pull/3356),
   which this is based on.

## Checklist

- [x] Adversarial review of the diff
- [x] Rules review against `standards/miniforge`
- [x] Tests for every changed behavior
- [ ] CI green
- [ ] Copilot review answered
