<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a linter that never finished is not the implementer's to fix

## Overview

The `:lint` gate denied a linter stopped at its time limit the same way as one
that found a fault, and the implementer was told to repair it. Now the gate runs
that linter again, and a check that still never finishes ends the phase with a
verdict of its own that names the check.

## Motivation

In a dogfood run on 2026-12-25, task 3's first two lint denials were both
time-outs. The linter had spent its three minutes waiting for a busy machine
and reported nothing about the code. The implementer was told its change had
failed the check, so it rewrote working code twice. The third denial was a real
finding (SL003), but the three-in-a-row limit was spent and the task failed.

## Changes in Detail

1. **The gate runs a timed-out linter again** (`gate.lint.command`), three times
   in all, or as many as the linter's new optional `:max-runs` says. A linter
   that ends any other way runs once, as before.
2. **The gate marks an error that says nothing about the code**
   (`gate.lint.finding`). A linter that was stopped at its limit, was
   interrupted or could not start gets `:check/unfinished`: the reason, without
   the linter's output. The gate still denies.
3. **Two new verdicts.** When every error of every failed gate has that mark,
   implement ends with `:implement/check-unfinished` and verify with
   `:verify/check-unfinished`. Both are infrastructure verdicts, so neither
   sends the change back to implement.
   1. Implement's ends the run. A retry would pay for another agent turn, which
      cannot make the check finish.
   2. Verify's gets the one infrastructure retry a verify time-out gets.
4. **The implementer never sees these errors.** When a real finding sits beside
   one, the change goes back with the finding alone. The same holds for the
   run's earlier denials.
5. **The phase error holds the reason only.** The task graph reads that message
   for rate limits, and a linter's output can name one that is not the model's.
6. **A time-out inside a container or a pod is reported as one.** Both executors
   returned exit code 124 and nothing else, which a command can also return
   itself. The result now also has `:timed-out? true` when that code came back
   after the deadline had passed. Verify already read that key for its test run,
   so a test run stopped in a container now counts there as timed out, not as
   failing tests. One stopped before it printed a summary does too; verify no
   longer calls that a parse error, which it sends back to implement.
7. **A linter that a policy rule runs keeps the mark.** A rule with the `:lint`
   capability reports through `:policy-verify`, which turned the linter's error
   into a plain one. When a finding and an unfinished check come together, the
   error names the finding.
8. `phase-retried-verdicts` is now `unretried-verdicts`, since it holds a verdict
   that no phase retried.
9. The readme and the comments in `.miniforge/config.edn` describe the new
   behavior.

Three limits:

1. A change can itself make a linter hang or fail to start, for example by
   breaking a script the linter runs. The gate cannot tell that from a slow
   machine, so the run ends and names the check.
2. A linter that always hangs now takes three times its limit to be reported.
3. In a container or a pod the gate tells only a time-out from a finding. A linter
   missing from the image, or a runtime that could not run it, still reads as a
   finding there, as before. The next change fixes that.

## Testing Plan

1. New unit tests cover how often a linter runs, which endings are marked, when a
   denial counts as unfinished, both phases' verdicts and errors, and what the
   implementer is told. The state-machine tests cover where each verdict leads.
2. Integration tests with real processes cover a linter past its limit, a command
   stopped at its deadline through each executor, a command that exits 124 by
   itself, and a policy rule whose linter cannot start.
3. The changed tests and the implement and verify suites pass under Babashka.
   CI runs them on the JVM.
4. 30 deliberate breakages of the new code each fail a test.
5. stratum-lint and clj-kondo are clean on every changed Clojure file.

## Deployment Plan

Merge. There is nothing to migrate: a declaration without `:max-runs` keeps
working, and its linter gets up to three runs.

## Related Issues/PRs

1. Found in the dogfood run that opened
   [#3341](https://github.com/miniforge-ai/miniforge/pull/3341) and
   [#3355](https://github.com/miniforge-ai/miniforge/pull/3355).

## Checklist

- [x] Adversarial review of the diff
- [x] Rules review against `standards/miniforge`
- [x] Tests for every changed behavior
- [ ] CI green
- [ ] Copilot review answered
