<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Check independent control at commit

## Overview

Check an already verified approval against the current worker, reviewer,
tenant, control identities and exact transaction.

## Motivation

A worker can open another session or use another principal under the
same person's control. Reading a prior operation must never confer
the right to approve that work.

## Changes in Detail

- Require a human reviewer in the same tenant. Compare both sessions,
  principals and controlling people. Refuse missing control bindings.
- Match the operation, task, attempt, transaction digest and both
  relationship revisions against the verified approval.
- Accept the issue instant and exclude the expiry instant.

## Testing Plan

Use synthetic identities and an isolated file ledger. Reopen the same
request with a new session and verify that its independent review still
requires another person. Exercise identity substitutions, mapping
changes, stale transactions, malformed records and validity boundaries.

## Deployment Plan

API surface class 1 uses internal EDN. Keep this gate inside the trusted
commit boundary. Supply an authenticated worker and reviewer, a verified
approval for the exact effect and a fresh tenant snapshot. The snapshot
must map each principal to its canonical controlling person, including
an agent's controller. Refuse missing or ambiguous identities upstream.

Recompute the digest over all consequential inputs, including the result,
object, run and lease when applicable. Hold the same authority revision
through dispatch. Separately check reviewer permission, live grants and
all effect conditions. This check cannot authenticate an approval,
authorize an action or consume a grant. On rollback keep dependent
operations disabled.

## Related Issues/PRs

- [Sandbox authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Standalone intent](https://github.com/miniforge-ai/miniforge/pull/3450)

## Checklist

- [x] Preserve the standalone admission contract and opt-in boundary.
- [x] Exercise same-person and same-session conflicts.
- [x] Keep all live service paths disabled.
