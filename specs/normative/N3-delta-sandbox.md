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

Base [N3 §§2–9](N3-event-stream.md). Scope [N16](N16-sandbox.md) only. Draft v1.0 payloads inherit N3 delivery
and redaction rules. No existing journal changes meaning. An incompatible change requires a new major
version. Implementations MUST validate the resource stream against the registry below. Unknown major versions
cannot drive actions.

For this independent stream only, the closed registry replaces the additive reader rules of N3 §§7.2–7.3.
Workflow event compatibility is unchanged. Advertise supported exact versions in `sandboxEventVersions`
(a string array) on N5 Sandbox capabilities. Clients select one advertised exact version using the
`Sandbox-Event-Version` request header for snapshots and replay. Version `1.0` is the sole v1 profile here.
Return 406 before streaming for missing or unsupported versions. Bind cursors to that version.
Producers and consumers MUST reject unexpected types, fields or versions within the selected profile.
On rejection, stop replay before advancing the cursor and report the incompatible observation.
New optional fields require a separately negotiated minor version. Never silently downgrade.

## Lifecycle stream

Use an independent authenticated Sandbox resource stream for all operations. Do not invent a workflow to
satisfy N3. These dotted names are Sandbox stream identifiers only. They MUST NOT appear as workflow
`:event/type` values. For workflow callers only, retain an authenticated correlation to the verified workflow
record, original attempt and fence generation.
Publishing a workflow correlation requires a separately registered extension under N3 §§3, 4.1
and 6.1, including its schema, emission point, scope and retention. Until then, emit no new workflow event. The
Sandbox stream is authoritative for resource observations. A mirrored event is not a second effect.

### V1 resource registry

Use UTF-8 JSON objects. Reject duplicate keys, unknown fields, nulls and wrong types. All fields are required
unless explicitly conditional. Strings are nonblank. A reference is an opaque string of 1–256 ASCII letters,
digits, hyphens or underscores. A UUID is a canonical lowercase UUID string. A time is a UTC RFC 3339 string
with a `Z` suffix.
Integers use decimal tokens from zero through the largest safe JSON integer (9007199254740991).

The envelope contains `version` (literal string `1.0`), `type` (the exact dotted string below), `eventId` (unique UUID),
`tenantId` and `operationId` (UUIDs), `occurredAt` and `recordedAt` (times), `producer` (reference),
`position` (positive integer) and `payload` (the closed object for that type).
Include `environmentId` (reference) whenever the observation concerns an existing environment, including
reset, exec, expiry and destroy, or a newly allocated target. Keep this binding through cleanup.
Omit it only for observations without an environment, including create before allocation.
For clone operations include `sourceEnvironmentId` (reference) once the source is authorized. Use
`environmentId` for the destination once allocated. Include `leaseGeneration` (positive integer) exactly for
lease effects on the identified target. An inaccessible foreign resource MUST NOT appear in the requester's
stream. Test all three bindings, pre-allocation failure, incompatible versions and cursor reuse across profiles.

Each table entry gives the exact payload keys and types. Alternatives in backticks are literal strings.

| Sandbox event | Payload |
|---|---|
| sandbox.requested | `action` reference, `requestRef` reference, `intentDigest` 64 lowercase hex characters (SHA-256), `policyRevision` reference |
| sandbox.decided | `decision` one of `allow`, `deny`, `indeterminate`, `reasonCode` reference, `decisionRef` reference |
| sandbox.transition | `from` and `to` state references, `revision` integer, `attemptRef` reference |
| sandbox.verified | `verifierRef` and `checkId` references, `status` one of `passed`, `failed`, `unrun`, `evidenceRef` reference |
| sandbox.access | `capability` and `grantRef` references, `change` one of `activate`, `withdraw`, `result` one of `applied`, `refused`, `unknown` |
| sandbox.cleanup | `resourceRef` reference, `status` one of `confirmed`, `pending`, `unknown`, `observationRef` reference |
| sandbox.usage | `accountingRef` reference, `start` and `end` times defining a nonempty half-open interval, `status` one of `reported`, `estimated`, `unknown` |

Emit each observation when its fact is durably recorded. Positions start at one and advance by one within
each tenant and operation.
References MUST NOT carry bearer credentials or raw claims. A denial MUST NOT reveal foreign object existence.

Atomically record intent before external effects. Replay from a durable cursor is at least once. Deduplicate by
producer and event ID. Reject conflicting repeats. Detect gaps and stale snapshots. A cursor outside retention
requires an authorized snapshot and watermark, followed by replay. Recheck authorization before every page and
after revocation. Never infer success from silence or use a subscription as an execution lease.

### Retention and recording failure

This registry assigns all seven Sandbox types to `:audit` under N3 §4.3.1. Retain each observation for at
least one year from recording or longer under documented deployment policy. Do not expire any while the
operation is live, reconciliation is pending or evidence holds apply. Once all constraints have elapsed,
only whole prefixes of an operation stream may expire. Track the earliest available position under N3 §4.3.2.

Apply N3 §§9.1–9.4. A recording failure MUST fail the triggering operation and consume no position.
Before dispatch, block the effect. If recording fails after dispatch, treat the effect as uncertain,
fence further use and reconcile independently before retry. Surface failure to the caller and through
the workflow failure path when applicable and available. A slow reader alone is not a recording failure.
For workflows the only exception remains N3 §9.1.1 within its stated limits.
Test failed writes before and after dispatch, extended holds and prefix expiry using a controlled clock.

#### Preauthorized standalone containment

For standalone operations only, the recording and construction rules in this delta cannot delay withdrawal
of access required by N16 §§2.2 and 5. Before granting access, require independent, prior authorization
for the controller to fence the exact tenant, environment UID and lease generation on expiry, revocation,
a verified release request or loss of provable authority. Arm fail-closed enforcement at the execution
and preview boundaries before activation.
Refuse activation if either enabled path could remain open during an audit outage or restart.

During an outage, enforce those fences, withdraw preview and stop renewal even without a new audit
acknowledgment. This allows no new access. A missing or mismatched binding cannot authorize a provider
mutation. Deny access locally and report unconfirmed containment. This exception never permits workload
execution, provisioning, recovery, reset, deletion or unrelated changes. Cleanup still needs separate authority.

The triggering operation remains failed. Report outstanding audit debt independently of observed containment.
Preserve the original binding, trigger, attempted actions and observations for audit retry. If persistence
also fails, report uncertainty and reconcile every potentially live binding from protected admission records
before reactivation. Never claim durable fencing without proof or invent a successful event on recovery.
Test revocation and expiry with recording unavailable, stale generations, restart, rejected execution and
preview access, and audit retry without replaying the original effect.

### Delivery and redaction

The registry carries identifiers, codes and measurements only. No field carries free text or raw content
of class `:payload` under N3 §8.4, including inside the JSON `payload` object. Use safe references at
construction. For this stream only, the following rule replaces N3 §8.2.
If a field would require a secret or a redaction marker, refuse the observation before sequencing.
Subject to the containment rules above, block dependent effects.
Record the failure separately without the sensitive value.
Never put a marker in a typed field.

For a field classified as restricted by deployment policy, enforce access at delivery for each recipient.
Sandbox replay requires authorization for the complete envelope. If any field is withheld, refuse the
whole page under N5 access rules with no cursor or watermark. Do the same for a restricted snapshot.
Never emit a partial envelope, skip a position or advance past withheld data. Test two recipients with
different field permissions and revocation between pages. Workflow projections retain N3 §8 unchanged.

## Conformance

`N3D.SB.1` — Test duplicate delivery, lost acknowledgement, out-of-order and late observations, missing
sequence, cursor expiry, stale attempt after restart, revoked stream and foreign tenant filters. Independent
coverage accounting belongs to #3154.
