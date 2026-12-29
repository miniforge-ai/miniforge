<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow-resume) Refuse attested history on the host

## Overview

This class 1 change extends workflow-resume. The CLI and operator cannot treat an attested run as a legacy local checkpoint.

## Motivation

A local mode in a mutable machine snapshot cannot authorize a signed run. Rewinding may discard that snapshot.

## Changes in Detail

Separate completion and definition selection to keep reconstruction within three strata.
Detect identity fields on the original manifest, snapshot and events. Refuse host continuation before pinning
or launching a retry.
Preserve read-only reconstruction for diagnostics.

## Testing Plan

Exercise local snapshots with partial bindings, malformed events, force, pin and rewind.
Check that no client or pipeline starts.

## Deployment Plan

Keep the existing governed and unknown mode refusals. Only a trusted controller can authorize signed continuation.
This guard cannot authenticate stripped history.

## Related Issues/PRs

Based on main. Builds on #2980 and the N2 requirements in #2859.

## Checklist

- [x] Keep read-only inspection available.
- [x] Refuse a downgrade before effects.
