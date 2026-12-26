<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: an interrupt ends a qualification run

## Overview

An interrupt, or a fatal error, now ends a run of `bb qualify` and of any port's
conformance checks. Before, a check that threw one was recorded as failed, and the run
went on to the next check and to the report.

## Motivation

Part of #2734. The review of #3478 asked what happens when the hosting-target command is
interrupted while its checks run. The check runner, the suite and the qualification runner
each caught the interrupt, although it says nothing of the target.

## Layer

Foundations: the `resource-cleanup` component. Domain: `conformance`, `qualification` and
`hosting-target`, which use it.

## Changes in Detail

1. `resource-cleanup`: `propagate-stop!` is new. It takes what a boundary caught, and
   throws on what must end the work: an interrupt, or an `Error` that is no failed
   assertion. For anything else it returns nil, and the boundary records the failure.
2. It searches causes and suppressed failures, in cycles too. The search is the one that
   `reaches?` made, now `find-in`. A file operation's interrupt counts as an interrupt.
3. `conformance/run`: a check that throws an interrupt ends the run.
4. `qualification/run-gate!`: a scenario that throws one ends the run. The build is not
   read again and no report is written. An interrupt while the report is written also ends
   the run. It was recorded as a write failure.
5. `hosting-target`: an adapter that throws one when it opens, or in its checks, ends the
   command. The run's temporary directory is still removed.

A failed assertion is still a failed check, and so is every other exception.

## Testing Plan

1. `resource-cleanup`: an interrupt and a fatal error, each thrown itself, as a cause, as
   suppressed, and as suppressed on a cause. A failed assertion, a cycle and nil throw
   nothing. A file operation's two interrupts.
2. `conformance`: three checks that throw an interrupt. No later check runs, and the
   thread stays interrupted.
3. `qualification`: a scenario and a report that are interrupted.
4. `hosting-target`: the whole command, on an adapter whose checks are interrupted.

The tests in 2 to 4 fail on the code before this change.

## Deployment Plan

Merge to main. No configuration changes. An interrupted run now leaves no report, where it
left one with every criterion failed or unrun.

## Related Issues/PRs

1. #2734: the hosting-target contract.
2. #3478: the registry adapter, which will use `propagate-stop!` when it closes.

## Checklist

- [x] Added or updated tests.
- [x] The interfaces say what ends a run.
