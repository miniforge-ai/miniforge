<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(sandbox): Delegate relationship checks through the component interface

## Overview

Move the implementation from the public namespace into the checker core.
Keep all three public functions, their arities and their documented contracts.

## Motivation

The N16 definition review prompted a second look at standard 210.
The checker also placed internal decisions and pagination in its interface.

## Changes in Detail

Keep policy compilation, workload bounds and filtering together in the internal namespace.
The interface validates policy shape and sanitizes invalid input before forwarding.
Only validated policies reach the compiler. Visibility and paging keep their arguments.
Cover a mapping revision change between pages while tenant and assignment revision stay fixed.

## Testing Plan

Run activation, decision and opt-in tests through the public namespace.
Remove the mapping revision from a disposable copy to confirm the regression test catches it.
Check Polylith, compatibility and the full affected suite.

## Deployment Plan

No new caller, permission or product dependency. Revert the move as one change if necessary.

## Related Issues/PRs

Follow-up to [the checker](https://github.com/miniforge-ai/miniforge/pull/3426)
under [Sandbox](https://github.com/miniforge-ai/miniforge/issues/3162).

## Checklist

- [x] Preserve public metadata and behavior.
- [x] Keep Jobs authorization unchanged.
