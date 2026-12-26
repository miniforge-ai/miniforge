<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Record failed full-stop outcomes against the original request

## Overview

Admit a failed full stop to the current journal only after its matching
request. Keep the failure even if the provider confirmed termination.

## Motivation

An audit outage cannot undo containment. It also cannot turn a failed
intervention into a successful stop. The controller needs to record
the actual results when the journal returns.

## Changes in detail

Bind the parent event ID to the committed full-stop request in the same
workflow. Check the action, target, identity digest and tenant context
both on append and on recovery. Reject mismatches before allocation.

Record admission, durable fencing, egress, credentials and termination
separately. Keep unknown external effects distinct from an empty list.
A request to terminate is not proof of termination. These records never
confer authority, invoke a provider or reopen a run.

## Testing plan

Reject missing, late and mismatched parents. Verify replay after reopen,
including a failed intervention with confirmed termination. Reject a
success claim, an incomplete result and unknown fields.

## Deployment plan

Upgrade journal readers before enabling any outcome producer. Existing
requests stay valid. This change does not enable a producer, certify
provider evidence or introduce successful completion events.

## Related PRs

Builds on #3137. Implements the failure side of N3 §3.15 and §9.1.1.

## Checklist

- [ ] Confirm both runtimes and hosted checks.
- [ ] Resolve findings and require both green reviews.
