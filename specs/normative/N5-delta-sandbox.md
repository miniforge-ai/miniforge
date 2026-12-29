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

### Inspection and reconnect

Authorized list entries and operation snapshots identify a discoverable allocated target by `environmentId`
(N3 reference). For clone this identifies the destination. Before allocation or without discovery, omit it.
For a new intent, inspect via `GET /v1/environments/{id}` with the negotiated N3 snapshot header. After a
fresh read check, return `environmentId` and current `revision` (monotonic integer) from one consistent read.
Include `leaseId` and `leaseGeneration` together only for the authenticated holder of a current active lease
with matching session and authority. Otherwise omit both. Never return bearer credentials. Disable caching.

After reconnect or stale revision, reauthenticate and inspect again. For a new command copy `revision` to
`expectedRevision` and supply both lease fields for fenced verbs. Without them refuse fenced calls.
Retry uncertain intent with the original request and key. Never silently rebind it to a new generation.
Test reconnect as holder, reader and revoked session, including rotation between inspection and dispatch.

### V1 mutation requests

Send exactly one `Idempotency-Key` header (case-sensitive value of 1–128 ASCII letters, digits, underscores
or hyphens) and a UTF-8 `application/json` object. Reject duplicate keys, nulls, unknown fields and
incorrect types. Use the reference, UUID and integer formats in the N3 Sandbox registry. Require
`version` (literal `"1.0"`) and `arguments` (closed object) on every request. The route selects the action.
Resolve the target from the project or plan in the arguments, or the operation or environment in the path.
Never accept caller, tenant authority or grants from this body.

For environment verbs (the actions route only) also require `expectedRevision` (integer) and,
exactly for fenced actions, `leaseId` (reference) and `leaseGeneration` (positive integer).
Match these to the protected lease and authenticated session.
Cleanup uses independent server-side authority even after the workload lease expires.
The following entries specify all argument fields for the initial profile. Every listed argument is required.

| POST route or environment verb | Fenced | Arguments |
|---|---|---|
| `/plans` | No | `project` (reference), `definition` (registered N16 ID string without leading colon), `definitionVersion` (nonblank string) |
| `/environments` | No | `planRef` (reference), `planDigest` (64 lowercase SHA-256 hex digits) |
| `reset` | Yes | `confirm` (literal `true`), restore the pinned baseline |
| `clone` | Yes | `destinationProject` (reference), clone the pinned baseline from the route's source |
| `exec` | Yes | `argv` (nonempty array of strings, nonblank program, no NULs), scoped to the workspace |
| `write-file` | Yes | `path` (nonblank workspace-relative string), `content` (standard padded Base64 string) |
| `preview` | Yes | `lifetimeSeconds` (positive integer bounded by lease and policy), for the endpoint in the plan |
| `revoke-preview` | No | `previewId` (reference to an issued preview for this environment) |
| `/operations/{id}/cancel` | No | `operationRevision` (integer from the target operation snapshot) |
| `destroy` | No | `confirm` (literal `true`) |

For example, creating from a plan sends the following body with a fresh key.

```json
{"version":"1.0","arguments":{"planRef":"sample","planDigest":"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"}}
```

Advertise supported verbs and enforce request size limits before dispatch. Confine file operations to the
active workspace, including when a link or path changes concurrently. Never interpolate arguments into a host
shell. Scope withdrawal and cancellation to their original targets. A release request cannot select a new
lease by replay. A matching retry recovers the original operation subject to read access, even if the
lease or revision has advanced. It cannot repeat an effect.
Reject an unsupported version or verb before effects. Use 400 for malformed requests. Matching intent compares
typed fields including the original revision and fence, independent of JSON object order. Confirmation never
substitutes for authorization. Test equal intent across clients and conflicting retries on changed inputs.

### Cancellation

Cancel by operation UUID even before allocation. No environment ID, environment revision or workload lease
is required. Require fresh control authorization on the stored operation and its scope at commit. Serialize
the revision check and durable cancellation against dispatch and completion. Reject a stale revision or a
terminal target with 409 after authorized retry lookup. The snapshot supplies `operationRevision`, a monotonic
integer incremented on each state change. Bind idempotency to the target UUID and supplied revision.
Reject cancellation of cancellation, withdrawal, fencing or cleanup with 409.
Return the cancellation operation reference on acceptance. Never treat acceptance as proof of containment.

If cancellation wins before dispatch, prevent allocation. If dispatch wins, prevent further work and reconcile
possible effects, including late allocation. Fence any newly allocated target and track independent cleanup
under N16 §5. Never delete an existing environment merely because a command was cancelled. Keep uncertainty
visible until independently resolved. Test both orders, a lost reply, restart, revoked control and a foreign UUID.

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
another stream. For an authorized cursor with watermark C (zero if omitted), compare the next requested
position C + 1 with `oldestAvailable`, the earliest retained position or the high watermark plus one if none
remain. The high watermark survives expiry. Reject a cursor ahead of it. Return 410 with `operationUrl` and
`oldestAvailable` only if C + 1 is strictly less than `oldestAvailable`. Fetch a new snapshot and resume
with its cursor. An observed gap also requires resynchronization.

For example, after positions one through five have fully expired, a snapshot at five resumes at six.
With no new observations return 200 and an empty page. A cursor at four needs recovery. Test both boundaries
and a concurrent append after the snapshot. Never require the event at C itself to remain available.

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
