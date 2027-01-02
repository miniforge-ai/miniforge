<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(ariadne): normalize disclosure policies and resolve model destinations

## Overview

Provide source policies and model destinations to the future disclosure decision as internal EDN contracts (API surface
class 1).
The caller supplies trusted policies and verified account records. Model output supplies neither.

## Motivation

Two customers can impose identical restrictions with different approval routes.
Two accounts serving the same model can have different recipients and processing terms.

## Changes in Detail

- Preserve authority and expiry polarity when combining source policies.
- Describe an authority's transformation rule without permitting a model to apply it.
- Resolve the endpoint and processing chain against current tenant and provider records.
- Use the HTTP client's URL selection rules and require a host observation for CLI destinations.
- Return typed refusals with system messages that omit request and credential data.

The LLM component uses the processor schema from `policy-clause`. Both components use `content-hash`.
The deliberation lab now includes `policy-clause` in its project dependencies.

## Testing Plan

- [x] Run all policy-clause and LLM test namespaces. All 398 tests and 2,360 assertions passed.
- [x] Check project composition with `bb poly:check` and regenerate the queue with `bb work:queue`.

## Deployment Plan

No credentials or grants are provisioned. These interfaces neither invoke a model nor authorize a disclosure.

## Related Issues and PRs

Base branch is `main`. Builds on #3848 and #3849.
See [Ariadne §13](../architecture/ariadne/tenancy-ownership-access.md#13-the-executable-contract).

## Checklist

- [x] Archive [disclosure clauses](../../work/done/ariadne-disclosure-clauses.spec.edn) and
  [destination bindings](../../work/done/ariadne-destination-bindings.spec.edn).
- [x] Keep disclosure decisions and transport enforcement in the [work queue](../../work/QUEUE.md).
