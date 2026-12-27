<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recover the environment scope for a queued create

## Overview

Resolve the original environment run, task and provider correlation for the trusted standalone issuer.

## Motivation

A controller can restart with several requests for the same plan. It needs the exact admission for one operation.
Reading the operation from a new session must never transfer the original authority.

## Changes in Detail

The API surface class 1 lookup confirms the reverse index and the immutable admission.
Check the original session, caller, principal, policy revisions and object permissions.
Return only the request, operation ID, scope and provider correlation to the issuer.
A reader can still inspect an authorized operation after a new login.

## Testing Plan

Reopen two admissions with the same plan. Verify distinct identities, stable recovery,
lost confirmation, replacement stores, rewritten records and revoked access.
Run admission tests, lint, Polylith and the stable suite.

## Deployment Plan

Call the lookup under the service authorization lock with current trusted inputs.
Revalidate the plan, policy, grant and stop state at dispatch. Never expose issuer inputs over HTTP.
On rollback pause new launches and keep the original admission and effect records.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Standalone acquisition](https://github.com/miniforge-ai/miniforge/pull/3487)

## Checklist

- [x] Keep issuer inputs separate from client projections.
- [x] Preserve existing read access rules and storage formats.
