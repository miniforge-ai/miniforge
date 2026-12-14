<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow-compliance-scanner): a repo left on a policy branch fails the execute phase

## Overview

The `:compliance-execute` phase reported success whatever its run refused. Now it
fails when the repo could not be switched back to where it started, and its metrics
count the refused files. Closes #3016.

## Motivation

`compliance-scanner/execute!` commits each rule's fixes on a branch of its own, then
switches the repo back (#2997). When the switch fails, the repo is left on the last
rule's branch. `mf scan --execute` exits 1 for that. The workflow did not: a caller
that read only its status went on working on a policy branch.

## Layer

Application: `workflow-compliance-scanner`. The check it needs is in
`compliance-scanner`.

## Changes in Detail

1. `phases.clj`:
   1. `enter-compliance-execute` returns an error result when a refusal says the repo
      was not switched back. The message names the repo and where it started. The
      output is kept, so the pull requests already opened can still be read.
   2. `leave-compliance-execute` then fails the phase, as the scan and plan phases do.
      The phase is not counted as completed.
   3. `:files-refused` in the phase's metrics is the number of refusals.
2. `compliance-scanner/return-failed?` says whether a refusal is that one. It was
   private to `mf scan`, which now uses it too.

### Decisions

1. Only a failed return fails the phase. A file that was not patched, as when it is a
   link, leaves the repo as the caller expects it, and `mf scan --execute` exits 0 for
   it. The new count reports it.
2. The count holds every refusal, the failed return included.

## Testing Plan

1. `execute_refusal_test.clj`: a run that refused a file and the return fails the
   phase, with the refusal's message and data as its error, and keeps its output. A
   run that refused nothing, or one file, completes and counts it.
2. The tests of `mf scan --execute` pass unchanged on the shared check.
3. 8 deliberate changes to the new code, one at a time, were each caught by a test.

## Deployment Plan

Merge to main. A workflow run that leaves the repo off its start now ends in failure.

## Related Issues/PRs

1. #3016: the issue.
2. #2997: made the switch back the normal case.

## Checklist

- [x] Added or updated tests.
- [x] Other refusals leave the phase's status as it was.
