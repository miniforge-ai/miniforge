<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# N16 — Miniforge Sandbox

**Version:** 0.1.0-draft
**Date:** 2026-12-19
**Status:** Proposed for review under [#3162](https://github.com/miniforge-ai/miniforge/issues/3162)
**Conformance:** Proposed requirements for opt-in Sandbox implementations only
**Spec ID:** `N16-sandbox-v1`

## 1. Scope and product boundary

Miniforge Sandbox runs reproducible application environments for people, test jobs, agents and individual DAG
tasks. An operator MUST be able to install, administer and remove it without installing mf, MFC, Fleet or
Paperclip. Local and deployed modes share one product and one set of semantics. Default projects MUST NOT depend
on opt-in environment bricks.

This extension specializes [N1](N1-architecture.md) §2.34 for workflow callers, [N2](N2-workflows.md) recovery,
[N4](N4-policy-packs.md) policy and [N11](N11-task-capsule-isolation.md) for governed execution. Its wire
amendments are [N3 events](N3-delta-sandbox.md), [N5 controls](N5-delta-sandbox.md) and [N6
evidence](N6-delta-sandbox.md). Workflow tools remain subject to [N10](N10-governed-tool-execution.md) where
applicable. This draft changes no existing closed schema. New universal concepts require review in N1 before
use. Each extension uses explicit version negotiation. Incompatible changes MUST increment the major version.
Before effects, refuse unknown major versions, unsupported mandatory capabilities and unknown security fields.

Compose `projects/sandbox` from thin bases and reusable components. Keep provider specifics behind existing
environment ports. Retain the current agent-environments and job-service opt-in projects. The client MAY operate
against a remote service alone. The service owns leases and reconciliation. Jobs owns workflow admission. A
management application owns assignment, never lease authority. Single-installation authentication, audit,
delegation, administration and isolation MUST work without a commercial service. Fleet coordination and pricing
remain separate decisions.

## 2. Ariadne and tenant boundaries

Apply [Ariadne v1.6.1][ariadne] §§4, 13.1–13.7.
Check the acting principal, relation and scoped object. Human roles bind through their tenant
and an engagement or project. Agent and workload delegations bind to credential-scoped principals. Every sandbox
has one owning tenant. Agents are actors, never substitute owners. Product entitlement alone MUST NOT grant
access to data.

### 2.1 Identity and relation sets

- Local mode MUST establish an explicit operator through protected OS-local credentials. Loopback, a request
  header or a display name alone is insufficient. A browser session needs a protected bootstrap, origin
  enforcement and CSRF protection. Remote serving requires explicit configuration, authenticated transport,
  tenant mapping and a trusted identity adapter. There is no default admin.
- The customer's identity provider owns authentication and assignments. Verify issuer, intended audience,
  lifetime, subject and tenant binding before mapping. Resolve issuer plus subject through trusted enrollment.
  Never key identity by email. Keep caller, human or workload principal, and acting agent separately
  attributable. A service credential MUST NOT assert arbitrary tenants.
- An immutable relation-set revision contains a namespaced identifier, version, applicable object kinds,
  permitted relations, pinned includes and supported restrictions. An administrator binds an issuer and tenant
  to allowed external group IDs or explicit set references, a scope and a specific revision. Resolve the include
  graph before activation. Reject cycles, unknown revisions, conflicting bindings, unsupported restrictions or
  silent widening. Never select latest at request time.
- Derive source-scoped tuples from verified assignments. Retain provenance, trusted expiry, mapping revision,
  source completeness and revocation watermark. A claim can select an allowed set but MUST NOT supply executable
  rules, arbitrary resource IDs or extra grants. Remove only facts from the affected source on authoritative
  removal. Incomplete group responses MUST NOT supply positive evidence for missing groups.
- Keep the existing Jobs Authorizer closed over run resources. Use a typed Sandbox resource adapter to a common
  checker. A separate decision reference can carry the relation basis and expiry without extending the existing
  three-field decision. A checker MAY use local evaluation or an externally managed relationship store with
  matching conformance. An indeterminate result MUST NOT authorize access. Bound graph depth, fan-out and total
  evaluation work. Exceeding a bound is indeterminate.

For example, an issuer-scoped group maps to developer@1 on project A. It permits creation using synthetic fixtures
and execution in owned project A environments. It does not grant execution on a coworker's environment,
publication, cross-project listing or access to private snapshots. Membership changes invalidate derived
authority. A release approver receives no shell rights by implication.

### 2.2 Decision and delegation

1. Resolve tenant and target from authenticated context and authoritative records. Apply checks to collection
   membership, totals, cursors, streams, files, logs and direct reads. Select authorized objects before
   pagination and recheck each page in a batch at a consistent revision. Hide inaccessible objects consistently.
   Never put tuples, tokens or secrets in user-visible evidence.
2. Intersect relationship permission, deployment policy, N11 isolation, data labels, destination, nonexpired
   delegation and actual lease scope. An explicit applicable denial wins. Every effect needs current valid
   authority. A plan or capability listing grants none.
3. Record a stable agent principal separately from its unique session, operation, run and attempt bindings as
   applicable. Require explicit parent authority, recipient, scope, expiry, depth and aggregate reservations.
   Subdelegation defaults off. Atomically reserve child spend, concurrency and counts against the parent across
   retries and siblings. A child cannot widen any axis. A worker cannot approve its own results through another
   session.
4. Issuer freshness policy MUST specify the source, maximum acceptable evidence age per operation, and behavior
   on outage. For immediate revocation, require a current authoritative check or a provably current revocation
   barrier. Never claim immediacy from cached tokens. Apply every known watermark at commit. If current
   authority cannot be proven, stop privileged operations, deny renewal, fence access and reconcile in-flight
   work. Keep separately authorized cleanup available.
5. Exercise races between check and effect using the existing transaction boundary. Require a provider fence or
   conditional write where the guarantee depends on it. If dispatch may have occurred, record uncertainty and
   reconcile. An unqualified provider MUST NOT advertise stronger semantics.

## 3. Authority at the execution boundary

A standalone admission MUST allocate durable operation and task identifiers in a distinct domain, with a
persisted mapping to environment run/task UUIDs. It MUST NOT fabricate an N1 workflow or impersonate a workflow
caller. Workflow admissions MUST verify the retained identity and current attempt, preserve mode and bind the
actual plan, caller, task and placement. Never infer local execution from missing claims. Before client creation
or acquisition on resume, verify the authenticated state and fence superseded ownership per N2 §8. Check current
rights independently of immutable signed inputs. Full stop retains precedence over ordinary lifecycle and export
under N11 §4.4.

The environment controller currently requires a live root provision grant for the acting principal. A child
grant MUST NOT be presented as a root. A trusted admission authority MAY issue a scoped provision grant only
under an approved contract that records and enforces its upstream authorization basis, revocation and reserved
limits throughout its lifetime. Until that link is enforceable, refuse delegated provision. Do not use ambient
service identity as a shortcut. Existing root and delegated restrictions continue to apply.

Persist logical request, canonical request fingerprint, intended action, attempt, target, expected revision and
provider correlation before dispatch. Repeating identical intent under the same tenant, caller, action and
idempotency key MUST return the existing operation subject to fresh read authorization. Bind the fingerprint to
the target, plan, actor, delegated session and applicable attempt and lease. Reject conflicts.
Read access alone MUST NOT permit redispatch. Resolve uncertain effects through provider
observations before retry. A newer lease generation fences stale callers, including after restart.

## 4. Definitions and resolution

A v1 definition is a closed, data-only EDN map. Required keys are `:id`, `:version`, `:isolation`, `:limits`,
`:lifetime-seconds`, `:services`, `:data` and `:readiness`. Optional keys are `:description`, `:egress` and
`:preview`. No evaluation, ambient credentials, implicit mounts or executable reader tags. Reject unknown
fields, duplicate keys, unbounded expansion and dependency cycles. JSON or YAML inputs MAY normalize to the same
typed values. Readers MUST agree on canonical identity.

All maps are closed. Fields are required unless marked optional. Integers use decimal notation without a
fraction or exponent and fit the JSON safe integer range. Normalize them to signed 64-bit integers.
A catalog reference is a namespaced keyword. Resolve each reference in the trusted catalog and pin the
immutable version and SHA-256 digest in the plan. Reject unresolved references and content mismatches.

- `:id` is a namespaced keyword and `:version` an immutable nonblank string. Optional `:description` is a
  string. `:isolation` is either `:isolation/shared-kernel` or `:isolation/dedicated-kernel`.
  `:lifetime-seconds` is a positive integer within the deployment limit.
- `:limits` contains positive integers `:cpu-millicores`, `:memory-mib` and `:storage-mib`. Translate them to
  `:limits/cpu-millicores`, `:limits/memory-mib` and `:limits/ephemeral-storage-mib` respectively.
  Persistent storage requires separate authorization.
- `:services` is a nonempty vector of maps with unique unqualified keyword `:name` and catalog reference
  `:artifact`. Optional `:depends-on` is a vector of distinct declared service names. Optional `:ports`
  is a vector of distinct integers from 1 through 65535. Normalize each missing vector to `[]`.
  Reject cycles and undeclared dependencies. Resolve ties in topological order by declaration order.
- `:readiness` is a nonempty vector of maps with `:service` (declared service name), `:check` (catalog
  reference) and `:timeout-seconds` (positive integer within the lifetime). Every check must pass.
- `:data` is exactly one of the shapes below, selected by the keyword `:kind`. Reject fields from other kinds.

| Kind | Fields required in addition to `:kind` |
|---|---|
| `:empty` | None. Initialize only the schema pinned by the service artifacts. |
| `:static` | `:fixture` catalog reference, `:schema-version` nonblank string and `:sha256` string of 64 lowercase hex digits. Verify the exact fixture bytes against this digest and the catalog pin before use. |
| `:synthetic` | `:profile` catalog reference, `:generator-version` and `:schema-version` nonblank strings, `:seed` integer and `:clock` UTC string in `Instant.toString` form. Pin the profile, generator and schema by digest. |

Compute the definition digest over the normalized EDN map, preserving vector order, using SHA-256 over
the `:miniforge/canonical-v1` bytes of N1 §2.34.1. Retain the definition and resolved inputs separately.
Test valid and invalid examples of all three data kinds, including fixture tampering and missing pins.

- A resolved plan pins service order, digests, generation recipe, declared clock, verified provider class,
  policy revision, network and access restrictions, expiry ceiling and definition digest. Use existing
  canonicalization contracts. Never hash secret values into public references. Bind immutable logical inputs
  separately from fresh allocation IDs.
- Show the operator a redacted plan, requested and available isolation, resource consumption and unsupported
  features. Reject a stale plan if its relevant inputs changed. A mutable tag changing after approval cannot
  change the bytes dispatched. Recheck provider capabilities and live preflight before allocation.

### 4.1 Network and preview policy

V1 MUST normalize omitted `:egress` to `:none` and omitted `:preview` to `:disabled` before hashing.
These defaults and their explicit forms are equivalent.

- `:egress` accepts only `:none` or `:restricted`. These bound outbound access beyond the declared service
  graph. For governed capsules use the stricter of this bound and the operator profile under
  [N11 egress §§1–3](N11-delta-2-egress-control.md). Standalone providers MUST enforce equivalent restrictions.
  Definitions cannot supply destinations or widen operator policy. If the resulting profile cannot support
  the service graph or required agent connectivity, reject the plan before allocation.
- `:preview` accepts only `:disabled` or a closed map with exactly `:service` (a declared service name keyword)
  and `:port` (an integer from 1 through 65535 declared by that service). The map selects an eligible endpoint.
  It grants no access. Issuance requires separate authorization under §5.

For JSON or YAML accept only the JSON data model, with exact case-sensitive strings for keys and keyword
values, without the leading colon. Convert only schema-designated keywords. For example, `"restricted"`
maps to `:restricted` and `{"service":"api","port":8080}` to `{:service :api :port 8080}`. Reject null,
duplicate or unknown keys, YAML aliases, tags and merges, quoted or fractional ports and implicit coercions.
Refuse any input that cannot reproduce the same typed EDN. Pin equal normalized digests across supported
readers and test extra fields, unknown services, undeclared ports and attempts to request unrestricted egress.

### 4.2 Local fixture

The following local fixture requires trusted catalog resolution.

```clojure
{:id :example/orders
 :version "1.0.0"
 :isolation :isolation/shared-kernel
 :limits {:cpu-millicores 1000 :memory-mib 2048 :storage-mib 4096}
 :lifetime-seconds 1800
 :services [{:name :db :artifact :example/orders-db-v1}
            {:name :api :artifact :example/orders-api-v1
             :depends-on [:db] :ports [8080]}]
 :data {:kind :synthetic :profile :example/overdue-order
        :generator-version "1.0.0" :schema-version "1"
        :seed 4281 :clock "2026-01-01T00:00:00Z"}
 :readiness [{:service :api :check :example/read-overdue-order
              :timeout-seconds 60}]}
```

## 5. Data and lifecycle

Empty, pinned static fixtures and deterministic synthetic profiles MUST be supported for the reference sample.
The synthetic profile pins seed, generator and schema versions, logical time, dependency ordering and scenario.
Compute a dataset fingerprint over normalized logical contents excluding volatile instance identifiers. Two
independent runs of the fixture MUST reproduce that fingerprint and required relationships. Validate schema,
referential integrity and an independent application-level read. Production imports are outside v1. Never fall
back to live data.

Creation moves through admitted, provisioning, seeding, verifying and ready. Track operation outcome,
environment health, access, and cleanup independently. Partial seeding or failed validation MUST withhold
readiness and previews. Reset requires separate permission, expected revision and destructive-action
confirmation. Quiesce writers and revoke stale access before replacing the dataset. A failed reset MUST NOT
expose partial state. Cloning the pinned baseline MUST allocate new resource identities, storage, credentials
and lease. Preview access requires a new grant. Copying mutable data requires a separate authorized snapshot
capability.

Standalone access requires the preauthorized outage fences in the [N3 Sandbox delta](N3-delta-sandbox.md).
On release or expiry the controller MUST fence execution and preview first, then reconcile provider resources
under independent cleanup authority bound to the exact resource UID and generation. Confirm absence
independently before reporting released. Unreachable providers yield unknown cleanup and visible retry debt.
Retained artifacts do not retain execution authority. A preview exposes only the named application endpoint
under a distinct origin, audience and bounded expiry. It MUST NOT route to the admin surface or expose the
interactive workspace. Integrate with #2513.

## 6. Local and server administration

Use the N5 delta for all human and tool operations. The UI MUST expose an environment list and activity
timeline, definition and data catalog, plan review, provider capability diagnostics, detail with service health,
access and preview management, cost coverage and cleanup status. Always show the active target and tenant.
Distinguish an expired entitlement, missing provider, policy refusal, transient outage and unverified cleanup
without leaking forbidden resource details. A fleet outage MUST NOT create a permissive fallback.

## 7. Distribution and minimal compliant implementation

Distribute a separately versioned miniforge-sandbox formula and service with an independent upgrade and rollback
procedure. Negotiate service API version, capabilities and isolation. mf supports disabled, existing local,
explicitly managed local and remote connection policies separately from whether execution requires Sandbox. Only
explicit operator consent enables automatic installation of verified compatible artifacts. Repository content
and agent tools cannot enable it. A missing required provider MUST fail closed. Upgrades drain or preserve
active leases and durable state. Removal MUST NOT silently delete user data.

The first local milestone requires installation without mf, an explicitly authenticated operator, one qualified
local provider, the sample through UI, CLI, HTTP and a plain MCP client, clone/reset, expiry, reconnect and
observed teardown. A server claim additionally requires federated assignments, multiple tenants, tested
revocation, authenticated remote administration and host-specific qualification. A local pass does not qualify
the server. A provider MAY omit unsupported VM, snapshot or preview capabilities if discovery and requests
agree. Each declared capability requires positive and negative evidence. See the N6 delta for the release
matrix.

## 8. Conformance

- `N16.SB.1` — Test scoped admission, revocation and delegation under N6 Sandbox A1–A3.
- `N16.SB.2` — Test definition resolution, replay, reset, clone and cleanup under A4–A7.
- `N16.SB.3` — Test transport parity, independent installation and qualified placement under A8–A10.

## Annex A — Implementation status (informative)

This proposal supplies no implementation or qualification evidence. The issue linked above tracks delivery.

[ariadne]: https://github.com/miniforge-ai/miniforge/blob/ariadne/v1.6.1/docs/architecture/ariadne/tenancy-ownership-access.md
