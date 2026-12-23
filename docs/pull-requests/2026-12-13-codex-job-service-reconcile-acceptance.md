<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): reconcile acceptance from the application's receipt

## Overview

Part of #2508. A trusted supervisor advances a persisted acceptance control
within its stored scope.

## Motivation

When an application has applied a decision but the response is lost, reading
its durable receipt lets the service recover the history without applying
the effect twice.

## Changes in Detail

- Read the exact decision receipt before attempting an application effect.
- Require current policy and target authority before first application.
- Preserve the applied state and verify it separately against the same receipt.

## Testing Plan

Run the job-service brick tests. The fixture denies copied authority, stale
policy and targets. A lost response followed by write outage leaves the
job validated and the control queued until the application receipt is read.
The provider sees one effect request.

## Deployment Plan

An application adapter must expose authoritative receipt lookup and recheck
current target, scope, revocation and policy atomically with the effect. Key
the effect by scope, run ID and control ID. The supplied fixture exercises
the port with a fictional authority.
