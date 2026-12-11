<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(caller-identity): reference identity adapter

## Overview

PR 3b of the plan for issue #2508, the authenticated durable pilot job API. It adds the reference identity
adapter to the `caller-identity` component and runs the conformance checks against it. It is stacked on
`feat/caller-identity-ports`, which defines the two identity ports and the conformance checks.

The reference adapter reads a static EDN directory that maps callers to the principals they may act for,
principals to their tenant, and principals to the run actions they may take on their own runs or on any run
in their tenant. It gives each tenant a policy revision: the content hash of that tenant's policy fields.

API surface class: 1 (internal EDN).

## The boundary

The reference adapter is not the production identity model. It exists so that the job service runs locally
and in tests, and so that the conformance checks have a model to run against. A consuming application
supplies its own adapter behind the same ports and runs the same checks.

## Layer

Domain. Adds to the opt-in `caller-identity` component. Base branch: `feat/caller-identity-ports`.

## Motivation

The ports PR leaves the job service with no adapter to run against, locally or in tests. This PR supplies one
and shows that the conformance checks pass against a real model, not only stubs.

## Changes in Detail

1. Reference adapter, under `components/caller-identity/src/ai/miniforge/caller_identity/reference/`:
   1. `directory.clj`: the closed directory schema. Validation names each problem: a map key that is not
      its entry's id, a member of an undefined tenant, or a caller acting for an undefined principal.
      `read-edn` reads a local file, never a URL, that holds exactly one EDN value; whitespace and
      comments may follow it. Anything else after the value, whole or truncated, is refused, so an edit
      appended to the file is never silently ignored. It returns an anomaly when it cannot read the file.
   2. `revision.clj`: the policy revision is a content hash of a versioned scheme tag and the tenant's
      policy fields: its id, its members' own-run and tenant-run grants, and the callers' delegations to
      its members. Display names and kinds are left out, so editing them moves no revision. The revision is
      64 hex characters, so it fits the ports PR's `PolicyRevision`.
   3. `adapter.clj`: implements both ports. It refuses an unknown caller, then a principal the caller may
      not act for, and gives the same refusal whether or not that principal exists. It authorizes only a
      principal the current directory still places in the acting tenant and only a run in that tenant. On
      the actor's own run, its own-run and tenant-run grants apply; on another member's run, only its
      tenant-run grants apply. The caller id in its material is trusted as given: the adapter proves
      nothing about the caller.
2. `interface.clj`: `reference-adapter` and `load-reference-adapter`.
3. `resources/config/caller-identity/messages/system.edn`: messages for the reference adapter's anomalies.
4. Wiring: `content-hash` added to the component, the `job-service` project and its `:necessary` list.

## Testing Plan

1. All 28 conformance checks pass against the reference adapter, with `ci/conformance-scenario` used as the
   directory as is:
   1. an unknown caller is refused;
   2. a principal the caller may not act for is refused, whether it is in the caller's tenant, in another
      tenant, or does not exist, and the last two give the same refusal, by anomaly type and subtype;
   3. a delegated principal gets its own tenant, and the answer names the caller that logged it in;
   4. a run in another tenant is refused, for reading and for controlling;
   5. own-run and tenant-wide grants: the owner reads and controls its run; a same-tenant principal without
      tenant-wide read is refused read and control; one with tenant-wide read can read and is refused control;
   6. acceptance: dave, with an own-run accept grant, accepts his run; alice, without one, is refused;
   7. submission: alice submits her run; carol, without a submit grant, is refused;
   8. the same scenario built twice gives a revision for each tenant, and the same ones. Each edit moves only
      its own tenant's revision: a tenant-run grant change and an own-run grant change in tenant-a, a caller
      newly acting for a tenant-a principal, and a grant change in tenant-b. Both tenants have a revision
      before and after each edit;
   9. one adapter, with no edit, names the same revision for every call in a tenant, across other actions,
      runs, actors and the other tenant's calls. The revision is computed from the directory on each call.
2. Reference adapter tests: each directory problem and schema violation; reading the file, including
   truncated EDN, an empty file, a missing file, and a second directory or a truncated form after the first
   (refused) or whitespace and a comment after it (read); the reason each kind of decision gives; a principal
   moved to another tenant after it authenticated; a tenant removed after its principal authenticated;
   display-name edits leave the revision unchanged; two tenants with the same grants get different revisions;
   under `*print-length*` 1, `*print-level*` 1 and `*print-meta*` true, each tenant's revision, with and without
   its delegations, equals the one computed without those bindings (#2760 pins them in `content-hash`).
3. The whole component suite and `opt-in-profile-test`: 15 tests, 83 assertions, 0 failures.
4. Mutation check: 25 mutants, each removing or bypassing one guard in the directory checks, the revision slice
   or the adapter. Every mutant made at least one test fail, including one that restores `read-string`, which
   reads the first form and ignores the rest. The 28 schema, port and conformance mutants from the ports PR
   also fail here. So does `content-hash` printing with a plain `pr-str`, under the printer-binding test.
5. clj-kondo and stratum-lint are clean on the changed files.

## Deployment Plan

None. The component is opt-in: no default project includes it, and nothing calls it yet.

## Related Issues/PRs

1. Issue #2508: authenticated durable pilot job API.
2. Base: `feat/caller-identity-ports`, the identity ports and conformance checks.

## Checklist

- [x] Reference adapter marked as reference, not the production identity model
- [x] Conformance checks run against the reference adapter
- [x] Revision hashes policy fields only
- [x] Refusal tests checked against mutants
- [ ] Copilot review addressed
