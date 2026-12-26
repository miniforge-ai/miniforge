<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Withdraw access during an audit outage

## Overview

Arm one standalone access window with verified prior authority to stop both execution and preview.

## Motivation

Loss of audit storage must never delay a stop. It cannot authorize deletion or a successful operation.

## Changes in Detail

- Bind both paths to one installation, session, environment and exact controller lease.
- Close locally before either stop. Never mutate a mismatched target. Retain both outcomes and pending audit debt.

## Testing Plan

Exercise expiry, clock loss and rollback, stale generations, interrupted access and a failed execution stop.
Check both outcomes and prove the window stays closed. Run Polylith, focused tests and the full test plan.

## Deployment Plan

Keep disabled until the service verifies the independent decision, durably registers the binding and arms both paths.
Require bounded, generation-conditional stops, a trusted clock and an independent expiry trigger.
Share one window per binding. Recheck current authority and the window under the dispatch fence at every use and renewal.
Persist debt separately. On restart or rollback deny access and reconcile all protected bindings before reactivation.

## Related Issues/PRs

- [Authority](https://github.com/miniforge-ai/miniforge/issues/3165) and [service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Standalone containment](../../specs/normative/N3-delta-sandbox.md#preauthorized-standalone-containment)

## Checklist

- [x] Keep cleanup authority separate and the triggering operation failed.
- [x] Leave provider wiring, audit reconciliation and live qualification open.
