<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(opsv): independently govern native load compensation

## Overview

API surface class 1: trusted-host stop and cleanup of proven experiment-owned
load resources using separate current recovery authority.

## Motivation

N7 §5.5 requires separately authorized load compensation on ordinary exits,
even when forward authority is revoked. An N8 §3.5 full stop prohibits that
compensation. A stop or delete acknowledgment proves neither termination
nor resource absence.

## Changes in Detail

Reuse the independently governed recovery
lifecycle, exact per-plan operation identities, fresh ownership and quiescence
constructors, conditional native providers and acknowledged N3/N6 evidence.
Recovery must preserve the original control binding and keep forward effects
fenced. Cleanup must not delete a running or unproven resource.
Separate runtime-owned operation permission and an exact current N4 effect
decision precede issuance and are checked again at dispatch. Plan approval alone
cannot authorize either effect. Reuse canonical request factories to bind fresh
UID/resource-version preconditions without copying native payloads.
Use one deadline for the cluster, namespace and Pod checks. Reuse
fixed recovery-slot matching from baseline restoration. Code-owned operation
factories select constructors, admission, exact authority and native dispatch.
Both operations use the retained attempt's recovery issuer and commit tracker
from #3180. The stop and cleanup tests fence the run after the durable claim
and require zero provider mutations.
After HTTP preparation the launch coordinator rechecks the same attempt,
current permission, grant and full-stop fence. Response observation runs
outside the permit. The shared recovery handoff defers interruption until
the transaction can record its outcome and revoke unused authority.

## Testing Plan

Compose real plan retention, native ownership, grant issuance, transactions,
journal and evidence with simulated HTTP. Cover revoked forward authority,
current policy, exact live UID/revision, quiescence, replay, uncertainty and
publication failures. Expire the deadline after both root reads and require
no Pod request, grant or transaction. Run strict design checks, affected
JVM products and fresh source and isolated package validation serially.

Reject permission claims in both the request and ownership settings before
reading the provider or issuing a grant. After preparation, cancel permission,
revoke or expire the grant, transfer the attempt and apply local or durable
full stops. Check that no PATCH or DELETE starts. Interrupt preparation,
start and observation separately; verify the journal matches the stored
outcome and that the caller receives the interrupt after cleanup.
Inject a fatal error while reconstructing each operation and again after
a simulated write. Expect zero writes and a failed record in the first
case, one write and an unknown outcome in the second. Verify audit order,
grant revocation and propagation of the original error in both cases.

### January 2 integration checks

The [signed integration](https://github.com/miniforge-ai/miniforge/commit/730a4aab4a6472e1e42379a5b615ca096ea39a52)
passed 81 JVM tests (3,513 assertions). Both CLI and TUI loaded the
recovery operations. All 71 checked sources and resources matched the
isolated CLI package. The package passed 60 tests (4,385 assertions)
without a production source overlay.
Package SHA-256: `75825cd81a5c2218adc0426496c0f788646b3fac44000608454af64253092447`.

Four native attempt-control tests passed 503 assertions each on Java
and the isolated Babashka package. They used standard timeouts, real
qualified local storage and simulated HTTP. The durable fence blocked
both writes after a full stop without a local notification. These checks
do not qualify a deployment or a host.

The storage guard runner now includes the effect transaction fixtures
needed to load those tests. The product and peer classpaths stay unchanged.

### Earlier January 1 recovery validation

The local integration of both child handoffs, guarded launch, the shared
ownership deadline and this change passed 48 JVM tests (2,110 assertions).
Both CLI and TUI loaded the recovery operations. The isolated CLI package
matched all 42 changed production sources and resources, then passed 25
tests (2,596 assertions) without a production source overlay.
Package SHA-256: `fd324a2cfd944fe59ec3a3cae37af0751b3093f04e2810f2e12c61b50487f036`.

The additional native storage regression uses the standard provider
timeout. Each allowed control submitted one simulated request. A durable
full stop after request preparation, without local notification, prevented
both stop and cleanup. Each transaction recorded failure and revoked its
grant. The three races passed 139 assertions on each of the JVM and the
isolated Babashka package. This tests the host's dispatch boundary, not
live Kubernetes containment or Pod termination.

### Earlier revisions

The initial native source and isolated-package matrix passed 196 tests /
6,420 assertions and 27 meaningful faults per mode.
After integrating the reviewed exact-effect admission prerequisite, both
consuming JVM products, structure, classpaths, strict lint, inferred strata and
a fresh CLI passed again. Current source and isolated package each passed
35 affected tests / 1,604 assertions and 20 meaningful faults.
These cover all current load execution, baseline restoration and changed absence
consumers. Unchanged lower native consumers retain the earlier broad proof.
Every fault produced assertion failures and zero errors.
Public permission documentation and default running-path coverage were added
after that matrix. Both real running-workflow cases passed source and unchanged
isolated-package validation, with 44 assertions per mode.

## Deployment Plan

No live effects, traffic, credentials, cluster access or experiment activation.

## Authorization review

Recovery after forward revocation implements the operator-approved N7 §5.5 and
N10 §1.5 contract, not an exception to those gates. The opaque original control,
authority directory, current-context reader and fence are trusted host values;
the closed serialized input cannot replace them. Recovery closes forward
admission and requires settled effects. It obtains a new exact N4 decision and
grant outside the stopped forward bag. It rechecks current operation permission,
native ownership, payload preconditions and grant validity at dispatch.
Plan approval alone and revoked forward authority grant no recovery permission.

Root traced both native operations through the actual issuer, durable claim and
provider dispatch. Real denial tests prove zero issuance before permission or
fresh-payload admission, and zero mutation after late permission changes.
Counterfactual removal of each admission guard produces assertion failures, not
errors. Private authority-directory mismatch, unproven ownership, physical-root
drift and arbitrary operation identities also refuse. No live authorization is
inferred from this review.

Main integration preserved the signed implementation and test tree. The
phase-opsv tree at both `969c24e7` and `0e18ae04` is
`afe4fff0c0fd54631bb533a1b4e0bb6cfd2fe190`; review clarifications do not change it.
The overview-review follow-up rebuilt the CLI at `0e18ae04`.
Five focused real authority tests / 356 assertions passed in both source and the isolated package.
No production-source overlay was used. This covers revoked forward grants,
separate exact recovery permission, ownership/directory/slot binding and fresh
pre-issuance payload preconditions. The tested package SHA-256 is
`4776adeaf8738fe38534cf61e53871a049eaccde5cf01f2bce7dec6b9e7378dc`.

## Related Issues/PRs

Builds on #2498, #3180, the native provider handoffs (#3158 and #3075)
and the guarded staging launch (#3831). It uses the shared
[owned Pod observation](2027-01-01-fix-opsv-owned-pod-observation.md).
The January 2 results cover the local attempt-control integration. The
earlier package and fault-injection results do not cover these changes.

## Checklist

- [x] Implement exact independently authorized stop and cleanup.
- [ ] Revalidate the current source, consuming products and isolated package.
- [x] Complete root adversarial and applicable standards review.
- [ ] Signed commits, current-head full review, all CI and owner merge.
