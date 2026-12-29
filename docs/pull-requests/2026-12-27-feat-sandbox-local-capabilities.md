<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Discover installed local operations

## Overview

Build the authenticated capabilities response and select handlers from one local route table.

## Motivation

An operator needs to know which service, tenant and identity will receive a request.
The service must also stop accepting a command when its route disappears.

## Changes in Detail

The API surface class 1 adapter builds fresh settings inside the authority lock.
It derives names and identifiers from enrollment and the trusted installation.
Check the local document with the same reader that clients use.
Require both recovery routes and a configured isolation profile before advertising create.
Require a current session for discovery and every command. Each handler checks its own object permissions.

## Testing Plan

Sign local requests using a disposable credential. Exercise stale sessions, mismatched tenants,
unsupported routes, a read-only installation and malformed offers. Check client negotiation,
project boundaries, lint, Polylith and the stable suite.

## Deployment Plan

Use protected local credentials and rebuild settings for every request under the host lock.
Register only deployed handlers and profiles with independent qualification evidence.
Keep that lock through response delivery. Recheck current authority before dispatch.
On rollback leave reads available for recovery and remove create from the route table.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Authenticated handler](https://github.com/miniforge-ai/miniforge/pull/3527)

## Checklist

- [x] Keep discovery behind authentication.
- [x] Keep grants and private route settings out of the response.
