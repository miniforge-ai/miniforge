<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Admit local creates and read operation history

## Overview

Connect authenticated local requests to the admission ledger and the operation journal.

## Motivation

The caller can lose the reply after admission. The service must recover the same request
without granting new access or exposing another operator's history.

## Changes in Detail

The API surface class 1 handler accepts commands from the enrolled request reader.
Check the principal, tenant and caller against the current service context.
Confirm admission and the first journal entry before returning an operation ID.
Authorize reads again and bind cursors to the login and policy revisions.
Check access to each item and the whole response. Report expired history to authorized readers.
Persist the original request time with admission. Until the first observation arrives,
return an authorized snapshot at position zero with a cursor that resumes at one.
Confirm the request time and event facts together from the same admission row.
Check the stream and the polling reference before returning an operation ID, including on retry.
Hide both matching and conflicting retries when either check fails. Only a visible conflict may return 409.
Check stream visibility before reading the admission index. Denied streams stay hidden even if a row is unavailable.
Report a temporary store outage or timeout during create as 503. Keep damaged and undiscoverable records hidden.
Check read authority on the original rows before confirming the exact index and admission.
Hide decode failures on either key. Keep a temporary read or confirmation outage distinct from a missing entry.
Select up to one position per KiB of response budget, with at least one for a nonempty page.
Refuse the whole page if any selected event is restricted. Check the encoded reply and cursor before delivery.
Return a small 503 for oversized snapshots, expiry notices and other replies.

## Testing Plan

Use private ledgers to exercise denial, a journal outage after admission, recovery, key reuse,
permission changes and expiry. Send a signed create through the installed routes.
Fail reads and confirmations separately at both admission keys while keeping the store identity valid.
Use the returned ID to read its snapshot and events. Withdraw the session and repeat the read.
Run project integration tests, discovery, focused checks and the stable suite.

## Deployment Plan

Keep the service opt-in. Supply the current enrollment, policy epoch, object checks and clock.
Pin the activated checker's revision in `:policy-revision` under the same lock.
Pass the trusted project target for a discovery check against the whole snapshot.
Keep that target in `:policy-project` after withdrawing the active plan so reads and retries continue.
Under the same lock, answer the `:allow?` discovery check for
`{:action :sandbox/discover :environmentId id}`. Only an explicit grant includes the ID.
Authorize the resulting projection and complete snapshot separately. Deny the whole page if either the source or
destination environment of an event is hidden.
An unavailable policy returns 503 before any operation lookup. Each object still needs its own check.
Existing admissions without a timestamp need a journal observation before a snapshot is available.
Serialize changes to authority through response delivery. Protect the ledgers and cursor keys.
The handler queues work. Provider dispatch requires a separate grant and fresh checks.
On rollback, stop accepting requests and keep both ledgers for reconciliation.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Standalone provision](https://github.com/miniforge-ai/miniforge/pull/3487)
- [Create progress](https://github.com/miniforge-ai/miniforge/pull/3556)

## Checklist

- [x] Refuse mismatched enrollment before any write.
- [x] Keep the integration tests outside the runtime classpath.
