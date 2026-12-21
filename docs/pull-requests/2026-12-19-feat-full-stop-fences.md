<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Bind a full-stop request to its local and durable fences

## Overview

After the host verifies a full-stop request, close local admission for
that workflow. Record the request and attempt the durable stop only
with the exact journal receipt.

## Motivation

Waiting for the journal can leave a queued launch eligible. A journal
outage must not prevent the local signal. It also cannot authorize an
unrecorded durable write or prove that a restart is safe.

## Changes in detail

The controller selects trusted resources by verified workflow UUID
and identity digest. It never accepts a storage path, handle or operation
from the caller. Signal local admission first. A missing handle or failed
signal must not suppress the audit or the independent storage attempt.

Keep local, audit and durable observations separate. Preserve the first
durable stop on retry. A journal retry never replays a fence operation.
No result here proves that external requests were recalled, the provider
terminated the runtime, or the intervention succeeded.

## Testing plan

Use independently signed run and approval fixtures. Verify refusal before
any effects, a foreign binding for the same UUID, journal outage, and
independent local and storage failures. On a temporary qualified store,
read back the exact stop and reject re-registration.

## Deployment plan

No live rollout. Bind trusted, nonblocking local handles and keep the
qualified root live for the run. Keep these observations in the controller.
External containment, outcome audit and restart require separate checks.

## Related PRs

Builds on #3134 and #3137 through the request recorder. The OPSV local
signal is provided by #3119.

## Checklist

- [ ] Verify both runtimes and current-head CI.
- [ ] Resolve all findings and obtain both green reviews.
