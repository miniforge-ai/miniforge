<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(gate): a warning for a finding main has keeps the linter's advice

**Branch:** `fix/lint-base-warning-advice`
**Base:** `main`

## Overview

When the task's base commit already has every finding a linter reports, the `:lint`
gate warns instead of denying. That warning now holds all the linter printed. It
held only the finding lines.

## Motivation

In the #3059 dogfood run, a task had to bring a file from four layers to three.
Main's version has four too, so the gate warned. Twice in a row Miniforge's reviewer
sent the change back and said to relabel the layers. After the second time the
implementer relabelled all of them and reported SL003 as fixed. The linter's autofix
sets such labels back, so the file still has four layers. A round took about an hour.

`bb lint:stratum-files` prints why above its findings: autofix computes the labels,
so changing them cannot clear SL003. #3237 added that for the same loop, and a
denial shows it. The warning dropped it, since the base's run prints the same line
and only findings were kept.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/lint/base.clj` | `outcome` gives `base-warning` every line of the run. |
| `gate/lint/check_test.clj` | Checks that the warning holds a line that is not a finding. |

The implementer's and the reviewer's prompts both show the warning as it is. When
the change adds findings of its own, the denial already held the linter's other
lines, so it stays as it was.

## Known limits

A linter's closing summary now shows in the warning too, as it does in a denial. The
limit on the length of a message applies as before.

## Testing Plan

1. `lint.check-test` and `lint.base-test`: 31 tests, 84 assertions, pass under
   Babashka. CI runs them on the JVM.
2. The new assertion fails without the change.

## Deployment Plan

None.

## Related Issues/PRs

1. #3237 added the explanation to `bb lint:stratum-files`.
2. #3059 is the issue whose dogfood run showed this.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Test added, and seen to fail without the change
