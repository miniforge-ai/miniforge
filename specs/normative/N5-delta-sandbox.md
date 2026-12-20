<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# N5 delta — Sandbox and supervisory controls

**Version:** 0.1.0-draft
**Date:** 2026-12-19
**Status:** Proposed for review under [#3162](https://github.com/miniforge-ai/miniforge/issues/3162)
**Conformance:** Proposed requirements for opt-in Sandbox implementations only
**Spec ID:** `N5-delta-sandbox-v1`

Base [N5 §§2–9](N5-cli-tui-api.md). Scope [N16](N16-sandbox.md) and optional consuming adapters. Proposed v1.0.
Breaking operations require a new major version. Discover capabilities before use. CLI spellings are proposed
pending collision checks. No dependency on a running supervisor.

## One operation contract

The service owns authorization, idempotency, resource lookup and effects. UI, CLI, MFC and MCP MUST call those
same operations. The proposed CLI is mfs. Use the `/v1` prefix for every route below. `GET /capabilities`
advertises supported operations, profiles and versions. GET /definitions, /environments and /operations/{id}
return authorized, bounded projections. POST /plans resolves a definition. POST /environments creates from a
reviewed plan. POST /environments/{id}/actions/{verb} requests a scoped mutation. GET /environments/{id}/events
accepts an opaque cursor.

Mutations require an authenticated actor, explicit target, idempotency key and versioned body. Use expected
revision on existing resources and current lease binding on fenced calls. Create requires a plan reference and
pinned digest. Resolve authority server-side. Return 202 with operation ID and authorized polling reference for
accepted asynchronous work. After a fresh read check a matching retry returns that operation before checking for
a stale revision. Check discoverability before revealing conflicts. Return 409 for differing intent or stale
revisions, 401 for absent authentication, 403 for forbidden operations, uniform 404 for undiscoverable objects,
422 for unsatisfied definitions and 503 for unavailable authority. No unavailable check falls back to allow.
Clients MUST distinguish accepted, pending, failed, uncertain and verified success.

| Action group | CLI and UI | MCP tools, proposed | Minimum authorization |
|---|---|---|---|
| Discovery | catalog, inspect, activity | sandbox_list_definitions, sandbox_inspect, sandbox_events | scoped discover/read and separate log access |
| Plan and launch | plan, create, wait | sandbox_plan, sandbox_create, sandbox_status | resolve, provision, read own operation |
| Data | profile selection, reset, clone | sandbox_reset, sandbox_clone | dataset/profile rights, reset or source read plus destination create |
| Workspace | terminal, files, artifacts | sandbox_exec, sandbox_read_file, sandbox_write_file, sandbox_artifacts | explicit per-operation authority inside active lease |
| Sharing | issue or revoke preview | sandbox_preview, sandbox_revoke_preview | separately granted publication or withdrawal |
| Lifecycle | cancel and destroy | sandbox_cancel, sandbox_destroy | scoped control or release |

Every tool MUST have closed typed inputs and bounded structured outputs. Never expose a host command, ambient
kubeconfig or automatic install through tool arguments. Sanitize logs and paginate results. The caller
references an operation, never provides an authorization decision. Disconnect does not cancel work or extend a
grant. Reattach after reauthentication and a new scoped read check. Avoid duplicate work across transport
changes.

### Operation replay

Negotiate the [N3 Sandbox stream version](N3-delta-sandbox.md) for snapshots and replay.
Every durable operation, including a create that fails before allocation, has a service-assigned UUID.
An authorized asynchronous acceptance or recorded failure response MUST include `operationId` and
`operationUrl` (`/v1/operations/{id}`). An authorized retry of the same intent recovers these references.
Authentication failures and undiscoverable targets return no operation references.

`GET /v1/operations/{id}` returns the authorized state snapshot with its inclusive `position` watermark
(zero before the first observation), `eventsUrl` (`/v1/operations/{id}/events`) and an opaque `cursor`
encoding that same watermark, all from a consistent read. No environment ID is required. A GET on that URL without
a cursor starts at position one. With `?cursor=...` it resumes strictly after the encoded watermark.
Return a bounded ordered `events` array of N3 Sandbox envelopes and a `nextCursor` after the last returned
position. Empty pages keep the input watermark (zero for the initial request).
Bind cursors to tenant, resource, caller and authorization scope.
Reauthorize every read, including snapshot recovery. Reject invalid or mismatched cursors without disclosing
another stream. For an authorized cursor or starting position outside retention, return 410 with
`operationUrl` and `oldestAvailable` (the earliest retained position, or the next position if none remain).
Fetch a new snapshot and resume with its cursor. An observed gap also requires resynchronization.

The environment activity route is a separate authorized projection. It MUST NOT substitute for operation
replay. Test a pre-allocation failure, lost response, expired cursor and revocation during replay.

## Supervisory integration

Provide separate opt-in Sandbox, Jobs and MFC tool surfaces. Jobs delegates submission, status, incremental
events, evidence, cancellation and supported resume to the existing service. Preserve execution, domain
acceptance and delivery separately. MFC permits observe, request intervention, pause, delegate and request
review only where supported. Keep the existing notification-only channel compatible. Authorization to view is
distinct from authorization to intervene, approve or grant. Apply the same aggregate depth, budget, expiry and
separation-of-duties checks across tools. A Paperclip assignment or callback is correlation only.

## Conformance

`N5D.SB.1` — Test all supported operations across transports under N6 Sandbox A8.

### Administration acceptance

One responsive client serves local and deployed targets. Start with a guided provider check and a real sample
launch. The plan screen MUST show source revision, resolved data, isolation, expiry, access, estimated
consumption and the target before confirmation. The detail screen MUST show service health, verification,
elapsed time, user actions, expiry, pending cleanup and redacted evidence. Use explicit confirmation for
destructive reset and release. Keep focus after asynchronous updates. All actions require keyboard access and
text status independent of color. Verify empty, loading, denied, partially seeded, offline, expired,
unknown-cost and cleanup-failure states on desktop and narrow screens. Test identical allowed and denied
operations across transports.
