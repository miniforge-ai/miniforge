<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(qualification): reject inspections for a different run

## Overview

The hosted native probe stops polling when inspection returns a job for a different run.

## Motivation

A valid job record can describe another run. Accepting its completion would attribute that
execution to the requested run. Polling again could hide a mismatch in a running job.

## Changes in Detail

After validating the job, the probe compares its run ID with the requested ID before
accepting a terminal state or retrying. A mismatch leaves execution empty and fails the
report. Cleanup still uses the original run ID and idempotency key.

## Testing Plan

Run `ai.miniforge.hosted-native-qualification.scenario-test` and the project integration
suite. Exercise matching, running and completed responses with the synthetic service.
Check the inspection count, public verdict, redaction and release.

## Deployment Plan

Use the updated probe on the next qualification run. The service wire contract is unchanged.
Synthetic tests establish no live verdict.

## Related Issues/PRs

[Issue #3151](https://github.com/miniforge-ai/miniforge/issues/3151) remains open for attempt,
lease, receipt, artifact and release lineage across restarts. Live qualification stays in
[#2516](https://github.com/miniforge-ai/miniforge/issues/2516).

Base branch is `main`. No prerequisite PRs.

## Checklist

- [x] Exercise the synthetic happy path and negative controls.
- [x] Check that the report omits the unrelated run ID.
