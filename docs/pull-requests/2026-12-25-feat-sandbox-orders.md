<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Reproduce the fictional orders dataset

## Overview

Build and store the reference orders dataset for a single environment.
A reader can verify an unpaid order and its customer after reopening the store.

## Motivation

A repeatable demo needs a known baseline. A reset must never expose half a
dataset. A payment in a clone must leave the source unchanged.

## Changes in Detail

- Generate canonical catalog entries for a built-in fixture, profile, schema
  and generator. Pin the exact shipped orders namespace including the generation
  code and parameters. A build missing that source cannot offer synthetic orders.
  Recheck each required pin against the built-in bytes.
- Support empty, static and seeded data. The seeded order falls due one day
  before the pinned clock. Fingerprint the logical rows separately from the plan.
- Store both tables in one conditional write. Bind the row to the environment,
  tenant and approved baseline. Check that only payment state changed before
  joining orders to customers. Validate the scope and rows before requesting
  exact confirmation on durable stores.
- Compare the confirmed value and revision under the write lock for payment
  and reset. Reject journals before seeding, including pinned journals.
- Seed only an unused store. Require the current application revision to pay
  an order or restore the baseline. Reject a different baseline before reading storage.
  A clone needs its own unused store.

## Testing Plan

Exercise invalid recipes, changed pins, a fixed fingerprint, malformed requests,
cross-environment reads, stale revisions, interrupted writes, missing durability
confirmation and restarts. Mutate the clone, check the source and reset the clone.
Run the opt-in checks and ledger tests. Verify the rows independently with a
read-only application query before declaring a real environment ready.

## Deployment Plan

Register this class 1 EDN interface only in the opt-in environment project and
development. Require conditional replacement and, for durable stores, exact
confirmation. Enroll and pin each protected file store. Give one service
exclusive control of the directory and its ancestors. Drain every handle
before maintenance. A value comparison cannot identify a physical directory.
Call `resolve-orders-plan` before approval and again with the approved digest
before allocation. It reproduces the baseline without opening storage. Even a
canonical clock can be too early for the overdue-order calculation.
The service must authenticate each request, supply
separate credentials and storage, and enforce the live lease. Before reset it must
confirm the action, fence access and quiesce writers. Disable callers and preserve
the stores on rollback. This component provides no provider qualification.

## Related Issues/PRs

- [Definitions and data](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Plan resolver](https://github.com/miniforge-ai/miniforge/pull/3427)
- [Service integration](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Use only fictional data and reject external data sources.
- [x] Keep the component out of default products.
- [x] Preserve the original dataset across a clone payment.
