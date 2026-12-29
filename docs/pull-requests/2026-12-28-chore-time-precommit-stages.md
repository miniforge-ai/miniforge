# chore: Time pre-commit stages

## Overview

Set `MINIFORGE_HOOK_TIMINGS=1` when running `bb pre-commit` to print each
task name on entry and its elapsed milliseconds on return.

## Motivation

A delayed commit can spend time waiting for capacity, running the checks or
signing. A start line without a finish line identifies where to inspect first.
It can also mean the task exited with an error.

## Changes in Detail

Babashka task callbacks use a monotonic clock and write to stderr. They
record task names only. They leave task scheduling and exit codes intact.
The final pre-commit task has its own duration after all dependencies finish.

## Testing Plan

Run the task callbacks against a temporary task graph. Check success, early
exit, silence outside the hook and exclusion of arguments. Exercise the
normal Git hook with the flag enabled.

## Deployment Plan

The feature is off by default. Remove the flag to disable timing output.
Updating the worktree brings in the callbacks without reinstalling Git hooks.

## Related Issues/PRs

The shared JVM queue investigation identified the need to separate stage
time from admission delays.

## Checklist

- [x] Exercise successful and failing tasks.
- [x] Preserve stdout and keep arguments out of timing messages.
