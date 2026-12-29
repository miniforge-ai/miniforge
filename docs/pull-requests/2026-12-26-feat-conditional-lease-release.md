<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment) — Check release permission after the intent write

## Overview

Allow the trusted controller caller to check time-limited cleanup authority immediately before a provider delete.

## Motivation

A caller can check a deadline, record its own audit intent and enter release with a valid decision. The controller
then records its lease cleanup intent. This second write can take the remaining time.

## Changes in Detail

API surface class 1 adds `release-if!` with a trusted zero-argument predicate. Keep the existing lease and ownership
checks. When a delete is needed, only true permits it after the ledger takes the intent. Otherwise record an
uncertain outcome and leave the environment fenced. A previously verified deletion needs no new provider call.
The original `release!` contract and provider protocol stay the same.

## Testing Plan

Advance the clock on the controller's first ledger write. Check the provider received no delete, the stored result
is uncertain and a fresh authorized retry succeeds. Also cover malformed and non-affirmative permissions,
ordinary release, concurrent cleanup and the provider contract. Run Polylith and the full suite.

## Deployment Plan

Callers must hold their own authority and target fence across release. Use a trusted bounded check and obtain
a fresh decision before retrying. The check governs this dispatch only. Keep other cleanup paths under separate
control. Preserve the lease ledger during rollback and disable dependent callers first.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Standalone cleanup](https://github.com/miniforge-ai/miniforge/pull/3515)

## Checklist

- [x] Keep the existing release path available.
- [x] Keep Sandbox dependencies out of the controller.
