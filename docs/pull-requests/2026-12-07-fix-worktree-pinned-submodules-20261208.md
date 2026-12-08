<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Prepare pinned submodules before handing a worktree to agents

## Overview

Task worktrees must contain their pinned submodule files before an agent starts.
A successful parent checkout does not populate submodules in a later linked worktree.

## Motivation

The hosted catalog agent could not read pinned engineering standards in its task worktree.
The outer Actions checkout had initialized them in a different directory.

## Changes in Detail

Initialize recursive submodules after worktree creation and before returning success.
Use the revision in each gitlink; do not update remote branches.
Force checkout mode so a configured submodule skip cannot report an empty worktree as ready.
Select all submodule paths explicitly and verify recursive status before reporting readiness.
Uninitialized, mismatched, or conflicted submodules fail acquisition even when Git exits successfully.
Bound the Git process tree with a two-minute configurable deadline and roll back failed initialization.
Load and validate that deadline before creating a checkout, so invalid configuration leaves no acquired resources.
Clean up interrupted Git commands with the interrupt temporarily cleared, then propagate cancellation with its flag restored.
Propagate explicit acquisition refusals through the workflow boundary, including local mode.
Match structured refusals directly and rethrow them with their original wrappers; preserve wrapped fatal and
interruption causes.
The DAG executor owns provisioning; workflow owns refusal propagation. No public interface changes or new external dependencies.

## Testing Plan

Cover successful initialization, initialization failure, and existing creation fallback paths.
Verify a real linked worktree can read its pinned standards.
Cover local refusal without a baseline guard and governed partial-acquisition cleanup.
Run normal hooks and current-head CI.

## Deployment Plan

Merge after current-head CI and Copilot review.
Retry hosted catalog work after the separate evidence-scope fix.

## Related Issues/PRs

Base branch: `main`. Depends on: none.
The catalog request translation fix is independently mergeable.

## Checklist

- [x] Keep pinned revisions and normal agent permissions.
- [x] Verify provisioning tests and live worktree reads.
