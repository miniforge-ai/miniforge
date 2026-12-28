<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Check relations on stored objects

## Overview

The opt-in environment project can check who may act on a Sandbox resource.
Jobs keeps its five actions and closed run contract.

## Motivation

A tenant can give a developer permission to read a project’s environments and run commands only on their own.
An agent with the same display name needs its own permission.

## Changes in Detail

- Pin mappings and sets. Reject cycles, missing pins and includes that remove a creator restriction.
- Report the failed pin, binding position or limit privately to the policy publisher.
- Bind one verified group to a bounded vector of typed sets. Count each binding against the work limit.
- Match the tenant, issuer, group, project, object kind and optional object ID. An applicable denial wins.
- Resolve humans through current controller records. Bind agents and services directly to principals.
- Filter before counting or paging. Recheck each watch delivery. Keep cursors in protected server state.

The adapter must supply complete verified assignments, an authenticated principal and current records at a consistent revision.
Advance the revision whenever the data or access changes. A relationship alone cannot authorize an effect.

## Testing Plan

Exercise bad registries, exhausted limits, same-name principals, missing assignments, cross-tenant records, denied
actions, withdrawal and stale cursors.
Run the opt-in checks, Jobs conformance and integration tests, workspace checks and affected project tests.

## Deployment Plan

No endpoint or provider changes. Only the opt-in project includes this component.
Identity verification and admission have separate gates.

## Related Issues/PRs

[Scoped checks](https://github.com/miniforge-ai/miniforge/issues/3163) implement
[N16 section 2](../../specs/normative/N16-sandbox.md) for the [Sandbox rollout](https://github.com/miniforge-ai/miniforge/issues/3162).

## Checklist

- [x] Cover failure and success on the same stored objects.
- [x] Keep Jobs and the default products unchanged.
