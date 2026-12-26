<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Read Job shutdown evidence from the controller

## Overview

Gather read-only observations in the order required by the capsule Job
exit verifier. Do not accept a target or selector from a workload.

## Motivation

A first-Pod lookup is not an inventory. A Job, attempt or protected
Pod set can change between provider reads.

## Changes in detail

Read the protected host and verify current ownership before the namespace
list. Read the Job and original Pod again, then refresh host state.
Require the same retained set and matching current Pod revision.
Only return scoped evidence. Preserve interruptions and fatal errors.

## Testing plan

Cover read order, stale ownership, changing inventory, Job and Pod
revisions, provider failures and interrupted reads on both runtimes.

## Deployment plan

No live reads or rollout. The trusted host must provide bounded readers
with a shared deadline, a complete inventory and a fresh unfiltered list.
This change does not implement durable inventory capture or prove isolation.

## Related PRs

Stack on the signed Job and sibling exit verification PR.

## Checklist

- [x] Keep privileged provider handles outside action data
- [ ] Pass public CI and both current-head reviews
