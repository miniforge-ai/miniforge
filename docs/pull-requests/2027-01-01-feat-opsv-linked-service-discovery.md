<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(evidence-bundle): list the services named by a sealed OPSV run

## Overview

API surface class 1: read-only service discovery for N7 §3.2 and N5 §3.2.6.

## Motivation

Selecting a service in Fleet requires its name. A repository name does not
identify a service, and a run can address more than one service.

## Changes in Detail

Given an authorized sealed bundle and finite positioned replay, return the
sorted, distinct service names that policy lookup can select. An admitted
target without selectable services yields an empty vector. Absent or
ambiguous targets yield nil, as in the existing lookup.

Both reads require the same seal, artifact references, workflow positions,
event version and unique target for the final pack. Only the navigation
list filters blank names. The policy reader still uses the full target set
to decide whether a run verdict applies to a single service.

## Testing Plan

Compare the list and the lookup on repeated events, earlier packs, multiple
services, malformed input, missing seals, unsupported versions, conflicting
plans and out-of-range records. Inject faults in plan selection, version
validation, sealing, ordering and verdict attribution. A broken guard must
produce assertion failures without test errors.

## Deployment Plan

This query does not fetch data, authenticate a caller, render the TUI or
infer deployment. Supply only a source authorized for the whole run.

## Related Issues/PRs

Complements [the run detail query](https://github.com/miniforge-ai/miniforge/pull/3835).

## Checklist

- [x] Use one admission rule for service selection and policy lookup.
- [x] Verify five independent fault cases with Babashka.
- [ ] Validate both runtimes on the final parent.
- [ ] Complete both review passes, hosted CI and gated merge.
