<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Replay a failed catalog request after a runtime repair

## Overview

A manual dispatch can retry one failed implementation using its original request artifact.
The candidate, attempt ID, source revision, and baseline remain fixed.

## Motivation

GitHub job reruns use the old workflow source, so they cannot load a newly merged runtime fix.
Creating another candidate would lose the original claim and consume another daily slot.

## Changes in Detail

Add an optional retry ID to manual dispatch and the catalog turn command.
Require a failed attempt, no active lane, and a completed previous run.
Refuse expired attempts before paid work; recovery does not reset the original validation deadline.
Confirm no PR exists before replaying the original artifact from the recorded repository run.
Validate immutable provenance and preserve each failure in retry history before enqueueing paid work.
Scheduled turns retain their existing selection and daily limit.

The CLI adapter owns recovery; no component interface or dependency changes.
The trusted cycle only handles data; the isolated implementation job retains its existing credentials.

## Testing Plan

Test exact replay, changed provenance, a busy lane, nonfailed status, and existing PR refusal.
Verify checkpoint-before-enqueue ordering and stable daily accounting.
Run normal hooks, actionlint, and current-head CI.

## Deployment Plan

Merge after current-head CI and Copilot review.
Use recovery after the separate scope and worktree fixes merge.
Keep recurring implementation disabled until a valid hosted outcome is verified.

## Related Issues/PRs

Base branch: `main`. Depends on: none.
The scope and worktree fixes are operational prerequisites for the first retry.

## Checklist

- [x] Preserve identity, provenance, failure history, and publication gates.
- [x] Verify recovery and workflow tests.
