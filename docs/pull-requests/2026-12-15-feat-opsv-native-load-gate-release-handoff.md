<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): hand off the governed load gate release

## Overview

Use the provider handoff for the conditional load gate-release PATCH.
The API surface remains class 1 (internal EDN).

## Motivation

An authorized submission should not hold admission during response
observation. Stop still needs to count the outstanding transaction.

## Changes in detail

Reconstruct the exact owned worker as before, recheck authorization,
and launch at most one PATCH. Observe its receipt after admission
returns and retain transaction accounting through final audit.
A receipt confirms gate release, not traffic, SLOs, or recovery.
Share the launch and interruption handling with inert Pod creation.
Retain the independent stop, pending reply and final audit regressions.
After request preparation, the same final check as Pod creation
refuses an expired or revoked grant or a stopped run before launch.
This forward check does not relax independent recovery admission.

Share provider preflight handling across replica trials, Pod creation and
gate release. A fatal error before dispatch is a confirmed non-submission.
Record failure, audit it and revoke the grant before rethrowing the original
error. Keep transport start outside that catch: a throwing start cannot
prove that no request was sent.

## Testing plan

Exercise the existing grant, identity, and provider refusal cases.
Verify that a stop during observation reports the effect unsettled
until receipt handling and durable settlement complete.
Inject fatal preflight failures in all three forward operations. Check
the stored reason, exact audit sequence, grant revocation, original error
and zero writes. Test failed HTTP preparation for gate release with
successful, refused and throwing final writes.

## Deployment plan

Target `main` after #3806. Verify the child-only diff and rerun all
gates on the retargeted head. This does not enable live experiments
or durable full-stop and restart.

## Related issues and PRs

This depends on [#3806: inert load creation handoff](https://github.com/miniforge-ai/miniforge/pull/3806),
which replaces #3072.

## Checklist

- [ ] Verify both runtimes and normal local gates.
- [ ] Pass CI and both reviews on the final target.
