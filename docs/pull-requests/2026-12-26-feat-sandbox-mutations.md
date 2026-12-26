<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Decode standalone mutation requests

## Overview

Validate the ten POST requests from the Sandbox v1 profile before accepting
an intent. The reader has no side effects and confers no authority.

## Motivation

An omitted generation could let an old client address a new lease. An extra
caller field could cause two transports to disagree about who requested a change.
Use one reader for the exact path, idempotency header values and raw body.

## Changes in Detail

- Share the strict UTF-8 reader with the observation decoder. Reject duplicate
  keys, extra documents and excessive nesting before validating the closed body.
- Preserve case in keys and references. Retain typed JSON arguments with string
  keys so member order does not affect intent comparison.
- Require revisions for environment actions. Require both lease fields on
  reset, clone, execution, file writes and preview creation. Cancel by operation
  UUID and operation revision, including before environment allocation.
- Reject noncanonical Base64, absolute paths, traversal and malformed argument
  vectors. Actual workspace confinement belongs at the time of use.

## Testing Plan

Exercise every route, remove every required field and add unknown fields.
Check retries with reordered members, partial and missing fences, ambiguous
headers, invalid UTF-8, duplicate keys and unsafe numeric tokens. Rerun the
observation, binding, plan and opt-in suites.

## Deployment Plan

Keep the project opt-in. This change adds no listener or command. The HTTP
adapter must bound the input stream before buffering, preserve duplicate
header values, check method and media type and authenticate each request.
The service must resolve the registered definition, authorize the actual
objects and enforce policy and lease limits before dispatch. Roll back by
removing the reader before adding consumers. There is no storage migration.

## Related Issues/PRs

- [Local service and clients](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Observation reader](https://github.com/miniforge-ai/miniforge/pull/3476)
- [Sandbox API](../../specs/normative/N5-delta-sandbox.md)

## Checklist

- [x] Keep the Jobs API and workflow stream unchanged.
- [x] Cover all ten routes and fail closed on malformed inputs.
- [x] Keep service activation and real-provider acceptance separate.
