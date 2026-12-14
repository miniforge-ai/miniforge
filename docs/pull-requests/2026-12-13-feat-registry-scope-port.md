<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(registry-scope): an image registry port, its fake and a conformance fixture

## Overview

This PR adds the `RegistryScope` port. It issues a push and pull credential
for one run's images, and revokes it. An in-memory fake and a conformance
fixture come with it. API surface class 1: in-process protocols and EDN
values.

## Motivation

Issue #2734 asks for a port, a fake, a local adapter and a conformance
fixture for each thing miniforge needs from its host. The image registry is
need 2 of the [hosting-target contract](../architecture/hosting-target-contract.md).
Nothing in miniforge issues registry credentials today.

## Layer

Application: a port, a fake and a test fixture. One new component, used
only by the opt-in `agent-environments` project.

## Changes in Detail

1. `registry-scope`, `interface/protocol.clj`: the `RegistryScope` protocol.
   1. `issue!`: a credential for a tenant id, a run id and an expiry. It
      covers `<registry>/<tenant>/<run>/` and nothing else. Each call issues
      another credential.
   2. `revoke!`: `:applied` once the registry confirmed it, `:uncertain`
      when that could not be confirmed.
   3. `probe`: the registry's host, or an anomaly.
2. `schema.clj`: the two shapes. Tenant and run ids are UUIDs, so an id
   cannot hold a `/`, and one run's prefix cannot begin another's.
3. `memory.clj`: the fake. It keeps the issuer and the registry that checks
   each push and pull.
4. `conformance.clj` and `conformance/access.clj`: the fixture, nine checks.
   1. `:check/probe-answers`: the registry names its host.
   2. `:check/own-prefix-allowed`: a credential is for the run asked for, on
      the host that `probe` names, no longer than asked. It pushes and pulls
      there.
   3. `:check/outside-prefix-refused`: it reaches no other run of its tenant
      and no other tenant, each holding an image. Nor does it reach the
      tenant's level, the top level, or a name that begins with the prefix's
      text.
   4. `:check/altered-secret-refused`: the same credential is refused with
      another secret. Five are tried: one changed at the start, one changed
      near the end, a longer one, none, and another credential's.
   5. `:check/expired-credential-refused`: it stops working at its expiry.
   6. `:check/revoked-credential-refused`: revoking ends it, can be
      repeated, and leaves the run's other credential working.
   7. `:check/unconfirmed-revocation-is-uncertain`: with the registry cut
      off, a revocation is not called applied.
   8. `:check/invalid-scope-refused`: no credential without a run, with a
      path for a tenant, without an expiry, or with one that has passed.
   9. `:check/issue-refused-to-others`: an identity that is not miniforge's
      gets no credential for a scope that gets miniforge one.
5. The hosting-target contract describes the port, its checks and what the
   adapter's owner supplies.

### Decisions

1. The checks use the registry itself, through a push and a pull the
   target's owner supplies. An issuer can describe a narrow credential that
   the registry does not enforce.
2. A push or pull that fails for another reason, such as a timeout, passes
   no check. Otherwise an unreachable registry would pass every refusal.
3. The secret changed "near the end" is changed four characters from it.
   Base64 text can decode to the same bytes when only its last character
   changes, so a correct registry could accept that one.

## Testing Plan

1. The fake passes all nine checks.
2. Broken registries each fail the checks that cover their fault, and no
   others. Two tables in `conformance_test.clj` list them.
3. A target without the three optional hooks leaves three checks unrun.
4. No result quotes a secret.
5. 45 deliberate changes to the new code, one at a time, were each caught by
   a test.

## Deployment Plan

Merge after the shared runner, which this branch is based on. No default
project contains the component, and nothing calls it yet.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2748: the contract. #2774 and #2782: the audit sink's port and fixture,
   whose shape this follows.

## Follow-ups

The local adapter: a registry in the local cluster behind a token service.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
- [x] No default behavior changes.
