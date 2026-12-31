<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli) Check every execution mode assertion on run and resume

## Overview

Accept the execution mode assertion on both resume commands. Refuse inconsistent or unknown values
before running the command, including through the `mf workflow execute` alias.

## Motivation

The packaged CLI refused the option on `mf resume`. On `mf run --resume`, a later flag could hide
an earlier request for governed execution.

## Changes in Detail

Check every mode assertion before invoking the handler. Reject mode options before the command and
normalize keyword spellings. Replay the command with each mode value attached to its flag so the JVM
parser keeps the original file or workflow ID. Reject a mismatch through the existing usage error path.

## Testing Plan

Exercise every path into the run and resume handlers with aliases, repeated values, contradictory values and a
positional argument after the flag. Run the packaged CLI against isolated checkpoints in quiet mode.

## Deployment Plan

The host still refuses governed, marked and ambiguous checkpoints. Only the protected controller can
verify signed history. No new execution path or configuration switch.

## Related Issues/PRs

Covers N5 section 2 under #2859. Builds on #2980 and #3173.

## Checklist

- [x] Keep the recorded identity authoritative.
- [x] Report inconsistent mode flags before dispatch.
