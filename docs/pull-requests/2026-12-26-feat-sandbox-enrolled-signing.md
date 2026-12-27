<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Sign requests with the enrolled local credential

## Overview

The trusted first-party client can sign a request for the enrolled human operator without reading key bytes itself.

## Motivation

A local command must authenticate after a restart. Using the existing credential reader keeps owner, link and
permission checks consistent with the receiving service.

## Changes in Detail

API surface class 1 exposes the closed unsigned form of the existing caller material. Validate it before signing.
Read one protected key under the rotation lock. Only return a signature when the local adapter authenticates
the same enrolled owner within the configured skew. Return a sanitized refusal otherwise.

## Testing Plan

Exercise malformed metadata, wrong identity, unsafe permissions, unavailable owner checks, rotation, stale
signatures and independent verification. Run focused and integration checks, Polylith and the full suite.

## Deployment Plan

Use only from trusted local code with bounded, client-constructed material and a dedicated operator credential.
Keep the signature private. Protect the path, ancestors and ACLs. The rotation monitor is process-local.
Keep the enrollment immutable across processes and stop clients and service before replacing the credential.
Recheck authorization on delivery. No listener, public signing endpoint or federated service is enabled.
Roll back with the local client. Existing signatures and credentials use the same format.

## Related Issues/PRs

- [Local service and client](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Local enrollment](https://github.com/miniforge-ai/miniforge/pull/3448)

## Checklist

- [x] Keep signing and admission separate.
- [x] Preserve the existing caller protocol.
