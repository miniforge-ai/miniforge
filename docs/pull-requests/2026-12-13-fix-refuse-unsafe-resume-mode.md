<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): require a recorded local mode before resuming on the host

## Overview

Only a checkpoint that records `:execution/mode :local` can resume on the host.
This covers `mf resume`, `mf run --resume` and automatic attempts through the same command.

## Motivation

A governed run could resume on the host when the launcher omitted the mode and
the user configuration allowed local execution. The runner already saves the
mode in the machine snapshot. The CLI discarded that evidence on a rewind and
let the runner default to local.

## Changes in Detail

- Keep the early checks for an explicit governed request and for configuration
  that requires governed execution.
- Read the original snapshot before pinning, rewinding, creating a client or
  running the pipeline. Refuse governed checkpoints, including conflicts with
  an explicit local request.
- Refuse missing or unrecognized modes, even with `--force`. Events alone
  cannot establish that the original run was local.
- Pass the checked mode to the pipeline even when a rewind drops the snapshot.

## Testing Plan

Run the CLI resume, execution mode, host path, launcher and resume record tests
alongside the workflow resume reconstruction, rewind and checkpoint read tests.
Check that refused attempts never pin, create a client or enter the pipeline.
Check that a local rewind still passes `:local` to the runner.

## Deployment Plan

Ship with the CLI. Operators with a legacy checkpoint that lacks a recognized
mode must start a new run. Fresh runs and the checkpoint format are unchanged.

The snapshot is unsigned. This interim check prevents an accidental downgrade.
It cannot detect someone changing the saved mode. Signed admission and governed
resume remain separate work.

## Related Issues/PRs

- Fixes #2848. The decision in #2911 supersedes the suggested local fallback for legacy runs.
- Extends #2847 with the first implementation step in #2859.

## Checklist

- [x] Trace the shared CLI path and the point where rewind discards the snapshot.
- [x] Exercise local, governed, missing and malformed modes.
- [x] Check that neither a caller override nor a new attempt ID grants local execution.
