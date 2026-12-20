<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# N3 delta — Sandbox observations

**Version:** 0.1.0-draft
**Date:** 2026-12-19
**Status:** Proposed for review under [#3162](https://github.com/miniforge-ai/miniforge/issues/3162)
**Conformance:** Proposed requirements for opt-in Sandbox implementations only
**Spec ID:** `N3-delta-sandbox-v1`

Base [N3 §§2–9](N3-event-stream.md). Scope [N16](N16-sandbox.md) only. Draft v1.0 payloads inherit N3 delivery,
redaction and extension rules. No existing journal changes meaning. An incompatible change requires a new major
version. Implementations MUST validate the resource stream against the registry below. Unknown major versions
cannot drive actions.

## Lifecycle stream

Use an independent authenticated Sandbox resource stream for all operations. Do not invent a workflow to
satisfy N3. These dotted names are Sandbox stream identifiers only. They MUST NOT appear as workflow
`:event/type` values. For workflow callers only, retain an authenticated correlation to the verified workflow
record, original attempt and fence generation.
Publishing a workflow correlation requires a separately registered extension under N3 §§3, 4.1
and 6.1, including its schema, emission point, scope and retention. Until then, emit no new workflow event. The
Sandbox stream is authoritative for resource observations. A mirrored event is not a second effect.

| Sandbox event | Required additional payload |
|---|---|
| sandbox.requested | action, logical request reference, intent digest, policy revision |
| sandbox.decided | allow, deny or indeterminate, bounded reason, decision reference |
| sandbox.transition | previous and resulting state, observed revision, attempt reference |
| sandbox.verified | verifier reference, check ID, passed, failed or unrun, evidence reference |
| sandbox.access | capability, grant reference, activation or withdrawal, result |
| sandbox.cleanup | resource reference, confirmed, pending or unknown, observation reference |
| sandbox.usage | accounting reference, interval, reported, estimated or unknown |

Each row belongs to one tenant and operation. Emit it when the corresponding fact is durably recorded. Retain it
through reconciliation and any applicable evidence hold. All rows MUST carry version, unique event ID, tenant
scope, service-assigned operation ID, occurrence and recording times, producer and monotonically increasing
stream position. Add environment ID after allocation and lease generation for lease effects. A denied request
MUST NOT disclose whether a foreign object exists. Use opaque references, never bearer credentials or raw
claims.

Atomically record intent before external effects. Replay from a durable cursor is at least once. Deduplicate by
producer and event ID. Reject conflicting repeats. Detect gaps and stale snapshots. A cursor outside retention
requires an authorized snapshot and watermark, followed by replay. Recheck authorization before every page and
after revocation. Never infer success from silence or use a subscription as an execution lease.

## Conformance

`N3D.SB.1` — Test duplicate delivery, lost acknowledgement, out-of-order and late observations, missing
sequence, cursor expiry, stale attempt after restart, revoked stream and foreign tenant filters. Independent
coverage accounting belongs to #3154.
