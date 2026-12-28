<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Frame one local HTTP exchange

## Overview

Read a single signed request and write one bounded reply on a private connection.

## Motivation

An HTTP adapter that joins duplicate fields can hide the original signature or key count.
Reading to the end of a connected stream can also wait forever for a client expecting its response.

## Changes in Detail

API surface class 2 supports a narrow local HTTP/1.1 profile. Require localhost, origin form, GET or POST,
and at most 8192 header bytes including the request line and final CRLF. Require an explicit decimal
Content-Length for POST. GET takes no body. Reject transfer codings, upgrades, browser origins and
ambiguous framing. Preserve header occurrences and body bytes for authentication.

Write only bounded JSON from the local handler with a byte count, no-store and connection close.
An invalid response writes nothing. A disconnect can follow acceptance.

## Testing Plan

Check exact limits, short bodies, unsupported fields, repeated proofs, mixed case, non-ASCII payloads and
forbidden response headers. Verify the existing request reader, opt-in boundary, Polylith and full suite.

## Deployment Plan

No listener starts. Use only with a protected, deadline-bound local connection. Close after one exchange
including refusals and I/O failures. Never forward, reuse the connection or retry a mutation implicitly.
Supply the enrolled reader, authorization fence and redacted handler response separately. Roll back with
the local adapter. No stored data changes.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Local handler](https://github.com/miniforge-ai/miniforge/pull/3527)
- [Operations](../../specs/normative/N5-delta-sandbox.md)

## Checklist

- [x] Keep the service opt-in.
- [x] Keep browser and remote serving separate.
