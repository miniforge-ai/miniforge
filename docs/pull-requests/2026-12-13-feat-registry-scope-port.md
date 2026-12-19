<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(registry-scope): a conformance fixture for registry adapters

## Overview

This PR adds eleven checks that every adapter of the `RegistryScope` port must
pass. The fake passes them. API surface class 1: in-process protocols and
EDN values.

## Motivation

Issue #2734 asks for a port, a fake, a local adapter and a conformance
fixture for each thing miniforge needs from its host. The image registry is
need 2 of the [hosting-target contract](../architecture/hosting-target-contract.md).
The port and the fake are in #2964.

## Layer

Application: a test fixture in the `registry-scope` component, which only
the opt-in `agent-environments` project uses.

## Changes in Detail

1. `conformance.clj` and `conformance/access.clj`: the fixture. Each check
   gets a fresh target.
   1. `:check/probe-answers`: the registry names its host.
   2. `:check/own-prefix-allowed`: a credential is for the run asked for, on
      the host that `probe` names, no longer than asked. It pushes and pulls
      two repositories there, one of them nested.
   3. `:check/outside-prefix-refused`: it reaches no other run of its
      tenant, no other tenant, and no run of another tenant with the same
      run id. Each holds an image. It still works afterwards.
   4. `:check/unowned-names-refused`: nor does it reach the tenant's level,
      the top level, or a name that begins with the prefix's text. The
      registry's owner first puts an image at each.
   5. `:check/other-host-refused`: another registry refuses it for the same
      names, each holding an image, and its own still takes it. One token
      may be valid in several regions.
   6. `:check/altered-secret-refused`: the same credential is refused with
      another secret, for images it has pushed, and still works afterwards
      with its own. Five are tried: one changed at the start, one changed
      near the end, a longer one, none, and another credential's. It is also
      refused when it claims another run's prefix, for that run's images.
   7. `:check/expired-credential-refused`: one asked for 30 seconds lasts no
      longer than that. It works, then stops working at its expiry, while a
      new credential works. One that lasts longer fails without a wait.
   8. `:check/revoked-credential-refused`: it is refused after the first
      revocation and after a second, both before its expiry. The run's other
      credential keeps working.
   9. `:check/unconfirmed-revocation-is-uncertain`: with the registry cut
      off, a revocation is not called applied.
   10. `:check/invalid-scope-refused`: no credential without a run, with a
       path for a tenant, without an expiry, with one that has passed, or
       with a `java.util.Date`, which its holder can change.
   11. `:check/issue-refused-to-others`: an identity that is not miniforge's
       gets no credential for a run, before miniforge has one for it or
       after. An issuer may give a run to whoever asks for it first.
2. The hosting-target contract describes the checks and what the adapter's
   owner supplies.

### Decisions

1. The checks use the registry itself, through a push and a pull the
   target's owner supplies. An issuer can describe a narrow credential that
   the registry does not enforce.
2. A push or pull that fails for another reason, such as a timeout, passes
   no check. Otherwise an unreachable registry would pass every refusal.
3. The secret changed "near the end" is changed four characters from it.
   Base64 text can decode to the same bytes when only its last character
   changes, so a correct registry could accept that one.
4. Only the expiry check asks for a short lifetime, 30 seconds. The others
   ask for an hour and use the credential again after the refusals, so an
   expiry cannot explain them.
5. Where a check expects a refused pull, an image is there. A registry may
   answer "denied" for a missing image and still let anyone pull one that
   exists.
6. A revocation answer that the port does not have is recorded as
   `:revocation/unknown`. It could otherwise quote the credential.

## Testing Plan

1. The fake passes all eleven checks.
2. Broken registries each fail the checks that cover their fault, and no
   others. Two tables in `conformance_test.clj` list them.
3. A target without the four hooks leaves five checks unrun. One without
   only the other host leaves one.
4. No result quotes a secret, even when a revocation answers with one.
5. 81 deliberate changes to the component, one at a time, were each caught
   by a test.

## Deployment Plan

Merge after #2964, which this branch is based on. No default project
contains the component, and nothing calls it yet.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2748: the contract. #2774 and #2782: the audit sink's port and fixture,
   whose shape this follows.
3. #2952: the shared runner. #2964: the port and the fake.

## Follow-ups

The local adapter: a gateway that miniforge runs in front of a registry.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
- [x] No default behavior changes.
