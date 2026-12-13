<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(job-service): reopen provider control history after a write outage

## Overview

Part of #2508. Reopen a file-backed job ledger after the provider has
recorded a fictional receipt and the job service's append was refused.

## Motivation

The job history and the application receipt can outlive separate
processes. Reconciliation must preserve both without applying the
control twice.

## Changes in Detail

The fixture persists the provider receipt separately, forces the job
history append to fail, and starts a new service over the original
ledger path. It verifies the queued, applied and verified event order.
A second fixture revokes the actor, advances the policy, and confirms
that both prevent the effect. It then reconciles one exact receipt
after a lost reply and a worker claim.

## Testing Plan

Run `clojure -M:poly test brick:job-service`. The replacement fails if
it ever calls the provider effect again.

## Deployment Plan

This qualification uses a temporary local ledger and synthetic receipts.

## Dependencies

- #2899 supplies provider control reconciliation.
