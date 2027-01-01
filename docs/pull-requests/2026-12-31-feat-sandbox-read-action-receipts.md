<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm reset and clone receipts from the protected stores

## Overview

Give a trusted local reader a class 1 lookup for an accepted data
operation and its independently confirmed result.

## Motivation

The replay verifier needs an expectation obtained independently of the
client response. After reconnect, preserve the distinction between
reading an existing result and authorizing an effect.

## Changes in Detail

Open the pinned store and verify the original admission and current
read access. Retrieve the independent observation under the service
lock. Require the signed decision, both transitions, the exact proof
and a ready projection. Check current read access again before releasing
the receipt. Return only the identifiers, revisions, digest and status
needed for comparison. Never return the lease or authorize dispatch.

On an authorized status read, check the current session and require
explicit permission to disclose the complete observation. Publish
only to the original registered installation, using the private,
durable file protocol used for create. A later command still needs
authorized replay. Reject conflicting or malformed records.

## Testing Plan

Try each incomplete prefix. Substitute a foreign session or operation.
Change either proof identifier. Reject loss of the service lock and
withdrawal during lookup. Check that a reader who cannot dispatch
can still retrieve both completed results. Exercise the installed
command across distinct invocations. Check missing disclosure authority,
wrong operator, target or session, changed result, withdrawal, and
loss of the service fence.

## Deployment Plan

Supply a protected, read-only observer and fresh authorization on
both objects. Bind the result to the enrolled service pins within the
trusted installation. For installed data receipts, configure
`service` with `:receipt-registry` carrying the same service fence,
registry and enrollment ports. Use the service target UUID string
as the approved installation target. Supply the session's action ports
with a read-only `:observe-result!` and an explicit `:disclose!` check.
Verify the actor can see every result field, including both objects
and evidence identifiers. Do not derive either decision from the wire.
Keep the client uncertain without a matching protected receipt.
Roll back by disconnecting the lookup. Preserve the admissions, signed
operation histories and independent evidence.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Client verification](https://github.com/miniforge-ai/miniforge/pull/3796)

## Checklist

- [x] Require a complete signed result and independent observation.
- [x] Check current access twice.
- [x] Keep reads independent of write approval.
