<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-store): retain the admitted job request

## Overview

Keep the decoded submit request with the run for #2508. A restarted service needs the original workflow inputs
and resource limits to recover work that was admitted before a runner could claim it.

## Layer

The JobStore port and its memory and ledger adapters.

## Changes in Detail

- An optional submit request must match the admitted workflow and request digest. A malformed request, workflow
  mismatch or digest mismatch is refused before the store reserves the idempotency key.
- Direct store callers receive the same I-JSON character validation as the wire contract before hashing.
- The run entry retains the winning claim's request. An identical submission reads the existing run, and an
  event append preserves the request across revisions.
- The request is available through the internal read-by-ID operation. Submit receipts, history and scope
  listings continue to return their existing records.

## Known Limits

Legacy runs lack a stored request. Recovery needs to account for those runs. Service admission and runner
recovery are follow-up changes.

## Testing

The JobStore suite passed 20 tests and 417 assertions. The new cases cover the memory adapter and reopen
both file-backed ledger implementations, replay the same request, append an event, and verify that an invalid
request leaves no reservation. They also read a legacy record written without a request.

## Deployment

The JobStore accepts the optional request field. The service will start supplying it in a follow-up.
