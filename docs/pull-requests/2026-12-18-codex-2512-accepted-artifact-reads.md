<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(artifact): authorize reads of accepted artifacts

## Overview

Compose retained candidate inspection with independently confirmed acceptance
and current reader authorization.

## Motivation

The hosted service needs a boundary that permits release to an authorized
reader only after verification and acceptance of the exact retained candidate.

## Changes in Detail

- Bind permission to the reader, tenant, run and immutable artifact ID.
- Require an independently confirmed approval of the entire candidate record.
- Recheck current scope, policy revision, label allowance and retention before
  returning the candidate and receipt.

Layer: application. API surface class 1, trusted in-process EDN. Base: `main`.
Depends on #3108 (retained candidate inspection) and the existing private
acceptance proof fields used by #3109.

## Testing Plan

Run `clojure -M:poly test brick:artifact` and normal pre-commit checks.
Use synthetic approval records and local or in-memory publication storage.

## Deployment Plan

The trusted caller supplies reader authorization, confirmation of prior durable
candidate publication and verified acceptance history. Neither worker content nor
a receipt claim supplied by a worker can provide this proof. Hosted service
composition, signed links, log streams, retention
cleanup and export dispatch remain follow-up work.

## Related Issues/PRs

- Part of #2512 (artifact access).
- #2508 (acceptance receipt records).

## Checklist

- [ ] Component tests and pre-commit pass.
- [ ] Required CI and current-head review pass.
