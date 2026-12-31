<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Publish an authenticated rewind before transferring a run

## Overview

Allow a controller to return to a completed phase of a nonterminal workflow.

The controller interface is Class 1 and uses internal EDN.

## Motivation

Restoring the old machine snapshot after removing phase results can skip the requested phase.
Reverting the authority store to an older generation could also revive a fenced attempt.

## Changes in Detail

Start from the current authenticated generation. Rebuild a safe pre-phase snapshot and retain the
earlier phase results and applicable workspace prefix. Keep the identity, spec and historical
artifacts. Consume a separate rewind permission and publish a new generation under live ownership.
An unconfirmed snapshot receipt leaves the ledger entry pending. A confirmed write proceeds through
ordinary continuation, which rechecks the new selection and fences the previous owner.

## Testing Plan

Use native run authority and a durable journal. Exercise wrong phases, denied permission, failed
validation, lost write receipt, a mutation by the snapshot builder, retained audit history and
the successor's resume receipt.

## Deployment Plan

Require host qualification of machine reconstruction, effect reconciliation, checkpoint storage,
authenticated physical location, archival and journal retention. The controller and its storage
locks must remain available until the synchronous operation finishes.

## Related Issues/PRs

N2 checkpoint delta sections 4, 5 and 9 under #2859. Uses #3193 and #3324.

## Checklist

- [x] Keep the signed identity and monotonic fence.
- [x] Preserve prior generations.
- [x] Require the requested phase in the reconstructed context.
