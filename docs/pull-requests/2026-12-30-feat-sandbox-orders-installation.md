<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Keep the original orders credential binding across restart

## Overview

Before provisioning, record the private credential verifier and file
identity for one local orders allocation. Keep the proof in its protected
file. The service reopens the signed allocation record after a lost reply.

## Motivation

A restarted controller must distinguish the original binding from a
replacement, a later revision or a copy from a different store.

## Changes in Detail

Enroll once under the service lock. Pin the installation ledger and
sign its acknowledged identity, generation, record key, revision, scope
and credential binding. Confirm the write and verify the same facts on
each lookup. The record supplies the expected file identity. Only the
credential driver can confirm the actual file at handoff.

## Testing Plan

Copy a valid signed row between stores that use the same signing key.
Change each allocation identifier, signing key and generation. Reopen
the original, refuse replacement even after file loss and reject a
second revision with identical content.

## Deployment Plan

Use a protected installation ledger, credential directory and signing
custody. Serialize enrollment and use with installation changes. Only
the verifier goes to the fixture. Withhold allocation if the initial
write or confirmation fails. Reconcile the original scope on restart.
On rollback retain both stores and the signing custody for recovery.
Never regenerate a missing proof for an active allocation.

## Related Issues/PRs

- [Private credential custody](https://github.com/miniforge-ai/miniforge/pull/3746)
- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Keep the credential outside the ledger and the public response.
- [x] Confirm the original signed row before use.
- [x] Test restart, substitution and missing credentials.
