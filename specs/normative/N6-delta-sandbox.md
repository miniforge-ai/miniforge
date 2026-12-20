<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# N6 delta — Sandbox evidence and release qualification

**Version:** 0.1.0-draft
**Date:** 2026-12-19
**Status:** Proposed for review under [#3162](https://github.com/miniforge-ai/miniforge/issues/3162)
**Conformance:** Proposed requirements for opt-in Sandbox implementations only
**Spec ID:** `N6-delta-sandbox-v1`

Base [N6 §§2–9](N6-evidence-provenance.md). Scope [N16](N16-sandbox.md) only. Bundle extension sandbox/v1.0.
Additive optional metadata only within this major. Reject unsupported versions for qualification. Standalone
evidence is independently scoped. For workflow evidence, bind the resource report as an artifact under N6 §§2–3.
Verify its digest, provenance, original attempt and N1 §2.34 record binding before accepting the join. Never
infer authority from that join.

## Evidence contract

A sandbox report MUST name the target class (synthetic, real local or hosted), revision, adapter versions,
qualification inventory revision, start/end times, configuration fingerprint and independent observer.
In the linked evidence record redacted references to the logical request, operation, acting principal,
authority decision and revisions, resolved definition, dataset, provider and relevant lease generations
where applicable. Workflow cases add verified workflow and attempt references.
Keep private correlation records separate from public synthetic reports.

Each required row includes scope, check, expected observation, observed status (pass, fail or unrun), source and
evidence reference or bounded missing reason. Missing, duplicate, foreign or conflicting evidence MUST NOT
qualify a scope. Preserve individual failures. An unrun check is never a pass. Independently observe resources,
applied isolation and application behavior. A provider capability declaration, worker assertion or successful
command exit is insufficient.

### Report format

Use one data-only UTF-8 EDN map per immutable report under N6 §5.3. Reject tags, duplicate keys, trailing
forms and unknown fields. The following keys are required unless marked optional. Strings are nonblank,
timestamps are UTC strings in `Instant.toString` form and digests are lowercase SHA-256 hex strings.

- `:report/version` is exactly `"sandbox/v1.0"`. A new minor version may add optional descriptive entries
  under `:metadata` only. Changed requirements or semantics require a new major version. Verify the exact
  supported version before qualification. Never interpret an unknown version as v1.0.
- `:target` is `:synthetic`, `:real-local` or `:hosted`. `:revision`, `:inventory-revision` and `:observer`
  are strings. `:adapters` maps adapter name strings to version strings. `:started-at` and `:ended-at`
  are ordered timestamps. `:configuration-digest` is a digest.
- `:checks` is a vector of closed maps with `:scope` and `:check` string identifiers from the frozen inventory,
  `:expected` and `:source` strings, and `:status` of `:pass`, `:fail` or `:unrun`. Include exactly one of
  `:evidence-ref` (opaque string) or `:missing-reason` (string up to 256 characters). A pass requires evidence.
  Resolve evidence against the protected records for that target and check, including the applicable
  correlation references above. A missing or mismatched record cannot support a pass.
- Optional `:metadata` maps string keys to string values. It cannot change any qualification decision.

Record the digest of the exact redacted report bytes in the trusted inventory receipt, outside the report.
Verify it before accepting the report. Workflow artifact and bundle integrity rules apply separately.
Test malformed encoding, unsupported versions, substituted evidence and changed bytes.

## Acceptance matrix

`N6D.SB.1` — Before testing, freeze the inventory, target, supported capabilities and expected observations. Run
denial controls before success cases and independently check access withdrawal and residue afterwards. A failed
control invalidates the run.

Local qualification MUST cover A1–A9 with local revocation in A2, plus A10 on the actual local provider. Server
qualification MUST repeat these checks on the server with federated A2 and hosted A10. Report optional MFC,
preview and native pilot results separately. An omitted profile confers no support claim.

| ID | Exercise | Required observation |
|---|---|---|
| A1 | Local operator, second tenant, unauthorized stream | Owner access works. No foreign object, count or cursor disclosure. |
| A2 | Local assignment removal or server group removal and stale IdP, temporary elevation expiry at commit | No new privileged effects after effective withdrawal. Record freshness bound and observed delay. |
| A3 | Same-name agents, child budgets, revoked ancestor, self-review | No cross-session authority, double reservation or self-approval. |
| A4 | Unsupported isolation, invalid dependency cycle, changed digest | Zero allocations and explicit refusal. |
| A5 | Recreate and clone the seeded sample, mutate one copy, fail a reset and retry | Matching baseline fingerprints, independent app read, no partial reset visible and no shared credentials, storage or writes. |
| A6 | Lost reply, duplicate request, controller restart | One logical operation and independently counted effects. Uncertain work stays visible. |
| A7 | Expire a lease during use, repeat expiry and revocation with recording unavailable, stale retry, failed cleanup | Access fenced. No stale write. Record failed audit and retry debt. Cleanup confirmed by independent inventory or reported outstanding. |
| A8 | UI/CLI/API/MCP parity, MFC optional supervisor | Equivalent denials, decision references and resume behavior without extra authority. |
| A9 | Install, upgrade, drain, rollback and remove | No implicit dependency, lost lease or silent data removal. Required unavailable provider refuses. |
| A10 | Real provider on each claimed target | Per-target confinement, separate tenant isolation and cleanup observations from #2734. Run #2516 separately for the native pilot. |

Record denominators, completion horizon, incomplete sources, failed attempts, unpriced costs and unresolved
resources in the linked inventory receipt. Preserve unknown cost independently of outcome. See #3153–#3155.
Publish no private identifiers, endpoint names, credentials, raw fixture payloads or customer records.
The release summary MUST distinguish passed, failed, unrun and explicitly unsupported optional profiles.
A supported profile cannot be relabeled optional after failure.
