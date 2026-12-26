<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recheck create access after reconnect

## Overview

Look up a standalone create by operation ID in the local admission ledger without scanning other operations.

## Motivation

The idempotency key identifies the original create. A reconnecting reader only has an operation ID. Neither
value establishes permission to see operation state or events.

## Changes in Detail

API surface class 1 adds `accept-create!` and `readable-create?` for the trusted local service. Confirm a separate
immutable reference under the tenant and operation ID before acknowledging the create. On a retry, reuse the
original admission and confirm or complete the same reference.

Confirm both stored rows and check the original operation, project, tenant and creator under the reader's
current relationships. Another principal can read with an independent grant. No admission authority transfers.

## Testing Plan

Exercise restart, denial, competing publishers, lost acknowledgements, replacement, a misdirected reference
and a failure confirming each row separately. Run the focused suite, Polylith and the full suite.

## Deployment Plan

Use a protected, pinned file ledger and one gate. Hold current authority stable through delivery. Authorize
the requested fields and events separately. Hide inaccessible IDs. Record required observations before
dispatch. After an uncertain result retry the original request and key.

The existing low-level `record-create!` API does not create references. Before exposing an older intent, accept
the same request under current authority. Preserve both immutable rows on rollback. No provider starts here.

## Related Issues/PRs

- [Local service and client](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Standalone admission](https://github.com/miniforge-ai/miniforge/issues/3165)

## Checklist

- [x] Keep read access separate from execution.
- [x] Keep other products unchanged.
