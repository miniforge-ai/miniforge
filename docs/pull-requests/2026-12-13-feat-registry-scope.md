<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(registry-scope): an image registry port and its in-memory fake

## Overview

This PR adds the `RegistryScope` port. It issues a push and pull credential
for one run's images, and revokes it. An in-memory fake comes with it. API
surface class 1: in-process protocols and EDN values.

## Motivation

Issue #2734 asks for a port, a fake, a local adapter and a conformance
fixture for each thing miniforge needs from its host. The image registry is
need 2 of the [hosting-target contract](../architecture/hosting-target-contract.md).
Nothing in miniforge issues registry credentials today.

This was the first commit of #2961. That PR now holds the conformance
fixture only, because both together passed the size limit.

## Layer

Application: a port and a fake. One new component, used only by the opt-in
`agent-environments` project.

## Changes in Detail

1. `registry-scope`, `interface/protocol.clj`: the `RegistryScope` protocol.
   1. `issue!`: a credential for a tenant id, a run id and an expiry. It
      covers `<registry>/<tenant>/<run>/` and nothing else. Each call issues
      another credential.
   2. `revoke!`: `:applied` once the registry confirmed it, `:uncertain`
      when that could not be confirmed.
   3. `probe`: the registry's host, or an anomaly.
2. `schema.clj`: the two shapes. Tenant and run ids are UUIDs, so an id
   cannot hold a `/`, and one run's prefix cannot begin another's. An expiry
   is an `Instant`. A `java.util.Date` is refused, since whoever holds one
   can change it after the credential was issued.
3. `memory.clj`: the fake. It keeps the issuer and the registry that checks
   each push and pull. It reads the time from a clock it is given.
4. The hosting-target contract describes the port.

## Testing Plan

1. `memory_test.clj` checks the fake against the port's promises:
   1. A credential works under its prefix only, with no part of it changed.
   2. It works until a nanosecond before its expiry, and ends there or once
      revoked. Revoking it again answers the same, and the run's other
      credential keeps working.
   3. A scope without a run or an expiry, with a path for a tenant or a
      `Date` for an expiry, or already expired gets no credential.
   4. A registry that is cut off confirms no revocation, and the credential
      still works.
2. 17 deliberate changes to the fake and the shapes, one at a time, were each
   caught by a test.

## Deployment Plan

Merge to main. No default project contains the component, and nothing calls
it yet.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2748: the contract.
3. #2961: the conformance fixture for this port, which merges after it.

## Follow-ups

The local adapter: a registry in the local cluster behind a token service.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
- [x] No default behavior changes.
