<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(execution-grant): advance retained attempt ownership

## Overview

Make the attempt UUID and its positive fence generation one indivisible value in the protected run record. This storage
transition builds on the single whole-file lock and guarded handoff in #3085.

## Motivation

A process that held a previous attempt can still know the correct workflow identity. A transfer needs to invalidate that
owner without replacing the workflow identity or permitting a stopped run to restart.

## Changes in detail

The controller supplies the verified identity and exact previous attempt, or an explicit unowned marker on first claim.
The store generates the next UUID and generation and compares the exact previous checksum under the original
bound lock. A legacy record without that binding can be stopped but cannot acquire an attempt.
Read back uncertain writes before deciding how to proceed. Re-registering cannot advance or clear an existing attempt.
Full stop retains the last owner as fenced history for containment and recovery, never as an active attempt.
The private launch snapshot remains read-only. An ownership transfer uses the compare-bound worker operation,
which requires an existing receipt and a checksum and cannot create a missing run.

This is the storage operation only. It does not verify signed claims, approve a transfer, grant authority to launch, or
substitute for a deployment that protects the authority store against rollback.

## Testing plan

Exercise two handoffs, stale owners, unbound and foreign identities, exhausted generations, lost acknowledgments,
reopening the store, and full stop. Run the contract and native integration cases under Babashka and Java 21.

Include the native attempt suite in the Linux ARM64 lock job. Run both
transfer races and legacy receipt refusal on each runtime. The fixture
does not qualify the runner's filesystem for deployment.

## Deployment plan

Follow the offline upgrade requirements in #3112. This change does not enable live dispatch.

## Related PRs

Depends on #3085. The dispatch check in #3094 consumes this exact owner.

## Checklist

Verify both runtimes, CI and both current-head reviews before merge.
