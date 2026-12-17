<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(execution-grant): advance retained attempt ownership

## Overview

Make the attempt UUID and its positive fence generation one indivisible value in the protected run record. This storage
transition builds on the protected launch binding in #3085.

## Motivation

A process that held a previous attempt can still know the correct workflow identity. A transfer needs to invalidate that
owner without replacing the workflow identity or permitting a stopped run to restart.

## Changes in detail

The controller supplies the verified identity and exact previous attempt, or an explicit unowned marker on first claim.
The store generates the next UUID and generation and compares the exact previous checksum under the original
bound lock. A legacy record without that binding can be stopped but cannot acquire an attempt.
Read back uncertain writes before deciding how to proceed. Re-registering cannot advance or clear an existing attempt.
Full stop retains the last owner as fenced history for containment and recovery, never as an active attempt.

This is the storage operation only. It does not verify signed claims, approve a transfer, grant authority to launch, or
substitute for a deployment that protects the authority store against rollback.

## Testing plan

Exercise two handoffs, stale owners, unbound and foreign identities, exhausted generations, lost acknowledgments,
reopening the store, and full stop. Run the contract and native integration cases under Babashka and Java 21.
