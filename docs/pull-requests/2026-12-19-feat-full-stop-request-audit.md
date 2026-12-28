<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Record an authorized full-stop request

## Overview

Bind the trusted controller to the current journal for a single workflow.
A durable request is neither permission nor confirmation of a stop.

## Motivation

N3 §9.1.1 distinguishes an authorization failure from an audit outage.
A missing acknowledgment cannot authorize work, and a retry must not
change the original outcome.

## Changes in detail

Check the live action and independently signed approval before touching
the journal. Publish the allowed action fields and votes, without the
controller's policy or signed records. Confirm the exact draft and sequence.

Retain the original failure and authorization in the host. A zero-argument
retry keeps the same draft after a lost acknowledgment. It cannot select a
new target or make a provider call. It cannot authorize a new intervention.

## Testing plan

Use a temporary journal with signed workflow and approval fixtures.
Refuse a changed action before stream access. Reject legacy streams and
foreign receipts. Lose an acknowledgment after commit, reopen the journal
and retry twice. Expect exactly one event.

## Deployment plan

Supply a trusted reader for the same durable journal across reopens.
Keep the private result in the host. Never return it to a listener.
No dispatch, live action, or restart-safe stop is enabled here.

## Related PRs

Requires the controller in #3134 and request profile in #3137.

## Checklist

- [ ] Confirm both runtimes and hosted checks.
- [ ] Verify both reviews on the signed head.
