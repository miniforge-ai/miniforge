<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Negotiate and submit one operation

## Overview

Give the local CLI a client for capabilities, create, status and operation events.

## Motivation

A missing reply can follow a successful write. Retrying a new intent could allocate a second environment.
The caller needs to distinguish acceptance, pending work, refusal and uncertainty.

## Changes in Detail

The API surface class 2 client validates commands before sending. Match the enrollment and installation
to the trusted pins. Check the advertised operation, isolation profile and stream version for every call.
Sign each request separately. Send a mutation once. Validate polling references and event pages against
the requested operation. Return a recovery instruction on a gap or confirmed expiry.

## Testing Plan

Use a private credential and a recording transport. Test malformed commands, foreign pins, loss after
dispatch, interruption, bounded replies, false success, cursor expiry and mismatched operations.
Run the focused client tests, lint, Polylith and the stable test suite.

## Deployment Plan

Supply a trusted transport that authenticates the peer, caps bytes, and disables retries and redirects.
Keep the enrollment and signing path private. After uncertain delivery recover the original intent and key.
Use a fresh authorized snapshot after expiry. Check continuity across pages before saving each cursor.
The client makes no readiness claim. Roll back by disconnecting the adapter and preserving unresolved intent.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Enrolled signing](https://github.com/miniforge-ai/miniforge/pull/3554)
- [CLI](https://github.com/miniforge-ai/miniforge/pull/3541)

## Checklist

- [x] Keep default products independent.
- [x] Keep credentials and signed requests out of results.
