<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow) Guard direct runner restores

## Overview

Reject controller-owned records and conflicting mode assertions at the legacy runner boundary.

## Motivation

Programmatic callers can bypass CLI reconstruction. Overwriting a snapshot's governed mode
with the host default can launch a worktree before context assembly.

## Changes in Detail

Check original options and the snapshot before physical root resolution, owner notification,
environment acquisition or context restoration. Keep the controller-only path separate.

## Testing Plan

Exercise partial identity markers, nested snapshot options and incompatible modes.
Check that no owner callback or acquisition occurs. Run runner and owner lock regressions.

## Deployment Plan

This is interim containment for the legacy runner. It does not authenticate stripped state.
Controller admission and live dispatch remain mandatory for attested work.

## Related Issues/PRs

Based on main. Complements #2980 and #3173 under #2859. No dependency on the CLI changes.

## Checklist

- [x] Refuse marked snapshots before launch.
- [x] Keep verification independent of the requested mode.
