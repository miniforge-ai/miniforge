<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recover reset and clone request events

## Overview

Confirm the first operation event for an authorized local reset or
clone. The new lifecycle functions have API surface class 1.

## Motivation

A disconnect can occur after request storage and before event
publication. Recovery needs the original operation, identity and
event. Repeating the provider action would risk a second change.

## Changes in Detail

Retain stable request and event identifiers alongside the signed
intent. Index the operation by tenant and verify the signed link to
the request key and both pinned stores. Check current access on
lookup and replay. Bind a reset to its environment and a clone to
its source. Return the operation ID from admission only after
confirming publication. No provider action runs here.

## Testing Plan

Withhold the journal, reopen it and replay the request before and
after expiry of the event payload. Check both event shapes, another
session, switched custody, journal substitution, lock loss during
authorization and an unavailable reader.

## Deployment Plan

Use protected file stores and persistent signing keys. Hold one
authority lock across admission and delivery. Supply the original
journal on restart and authorize the operation and its objects on
each read. The index alone cannot confirm publication. Keep new
admission disabled for legacy intents without event IDs and reconcile
those separately. To roll back, drain admission and retain the
request records, signed index, journals and keys.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Reset and clone intent](https://github.com/miniforge-ai/miniforge/pull/3771)

## Checklist

- [x] Confirm each signed index entry under the original scope.
- [x] Check permission on every lookup.
- [x] Keep provider effects separate from admission.
