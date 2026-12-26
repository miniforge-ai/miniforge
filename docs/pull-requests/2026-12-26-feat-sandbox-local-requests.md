<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Authenticate local HTTP requests

## Overview

Decode the signed first-party requests for the opt-in Sandbox project.
API surface class 2 uses the existing caller signature over the observed
request and the versioned N3 and N5 wire contracts.

## Motivation

The service needs to verify the exact bytes and request target it will use.
A duplicate key, rewritten query or replaced body could otherwise give the
signer and the operation handler different views of the same command.

## Changes in Detail

- Capture one bounded request before authentication. Compare header names
  case-insensitively and keep the signed values unchanged. Reject ambiguous
  or combined fields, cookie and bearer credentials, and content encodings.
- Check the enrolled local owner before parsing JSON or revealing route
  details. Decode mutations from the private copy used to compute the digest.
- Require the negotiated version for snapshots and replay. Retain the
  original query in the signature and pass one opaque cursor to the reader.
  The event version negotiates the representation separately from the
  caller signature. Only version 1.0 is accepted for those reads.

## Testing Plan

Use temporary owner-only credentials. Alter one signed field at a time,
rotate the credential and exercise valid reads and writes. Check malformed
headers, mutation input, duplicate cursors and unsupported versions.
Run the focused suites, opt-in isolation check, lint, Polylith and project tests.

## Deployment Plan

This change starts no listener. Use a trusted local transport that bounds
the request line, headers and body before buffering. Pass the unmodified
origin-form target, method, raw header pairs and bytes. Preserve duplicates
before any header merging. Reject ambiguous framing at the transport.
Use protected enrollment and rotation as in the
[local identity contract](../../specs/normative/N16-sandbox.md).
Keep enrollment stable through use and recheck current authority and
session at delivery or dispatch. Return no credentials and disable caching.
Rollback by withdrawing the adapter. No stored state changes.

## Related Issues/PRs

- [Sandbox service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Local identity](https://github.com/miniforge-ai/miniforge/pull/3448)
- [Mutation decoder](https://github.com/miniforge-ai/miniforge/pull/3481)

## Checklist

- [x] Keep the adapter opt-in and separate from browser sessions.
- [x] Preserve Jobs and the existing signature format.
- [x] Leave resource authorization to the shared service.
