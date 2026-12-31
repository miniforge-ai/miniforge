<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Check plan reviews against the signed request

## Overview

Allow the local operator to request a plan from an enrolled service
that advertises support. Check the review before returning it.

## Motivation

A valid JSON response for a different project or isolation profile
could lead the operator to approve the wrong plan.

## Changes in Detail

Copy the request before capability negotiation. Sign the copy and
match the response against the same bytes. Check the exact project,
definition and version. Require the selected isolation profile or
one of the offered profiles when the operator has no preference.

Check the complete local projection with at most 32 distinct services.
Require known fields, safe integers, private access, explicit cost
status and the data recipe for the selected kind. Treat missing or
malformed replies after transmission as uncertain. Never retry
automatically or start a create operation.

## Testing Plan

Change the input bytes during negotiation. Exercise the empty, static
and synthetic profiles and refuse mismatched selections, malformed
digests, repeated service names and private fields. Verify the number
of requests on an uncertain outcome.

## Deployment Plan

The client negotiates support before each request. Service registration
is separate. This local profile accepts unknown cost only. Keep the
review available to the operator for a separate create decision.
Withdraw the capability or roll back the client to disable the command.
Preserve the original key and request for explicit retries.

## Related Issues/PRs

- [Local plan handler](https://github.com/miniforge-ai/miniforge/pull/3763)
- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Match the signed request.
- [x] Keep review and launch separate.
- [x] Preserve explicit retry control.
