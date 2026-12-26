<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Dispatch containment only to the verified capsule

## Overview

Connect the N8 full-stop fence controller to the N11 §4.4 capsule
identity check. This is a host boundary, not an operator-facing API.

## Motivation

A Pod can be replaced while another control is in flight. An earlier
ownership check must not authorize the next operation on a replacement.

## Changes in detail

Use the authorized workflow UUID and digest to select protected bindings.
Attempt local fencing, request audit and permitted durable fencing first.
For each capsule, read the current signed workflow, reservation, attempt
and fresh provider state again before every available control. Pass only
the intervention, owner, immutable target and observed resource versions.
The host cannot provide a generic command through the action.

A missing port, changed identity, interruption or uncertain submission
does not suppress other checks. Restore interrupt status on exit.
The private result keeps the original fence and audit failures. It
distinguishes unavailable inventory from a known empty inventory. Neither
case establishes containment, termination or restart safety.

## Testing plan

Use the existing signed workflow and native identity fixtures. Simulate a
same-name replacement, changing revisions, unavailable inventory and audit,
interruption, thrown provider data, misleading responses, wrong owner and
wrong reservation. Run the capsule and authorization suites, pinned lint,
public CI and both reviews.

## Deployment plan

No live dispatch or infrastructure change. Keep dispatch disconnected until the host has a complete protected inventory.
Each bounded adapter must compare identity and revisions at mutation.
Require independent confirmation, exposure tracking and outcome audit. Do not roll back
existing fences or treat missing inventory as an empty run.

## Related PRs

Builds on #3150 and #3157.

## Checklist

- [x] Keep credentials, provider handles and command selection out of action data
- [x] Reject stale identity separately for every available control
- [ ] Public CI and both current-head reviews
