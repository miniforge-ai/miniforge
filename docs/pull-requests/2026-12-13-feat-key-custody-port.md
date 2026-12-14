<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(runtime-signing): a key custody port, its local adapter and a conformance fixture

## Overview

This PR adds the `KeyCustody` port to the `runtime-signing` component. It
signs bytes, verifies signatures and names its key, and never gives the key
back. The local adapter signs with today's owner-only key file. An
in-memory fake and a conformance fixture come with it. API surface class 1:
in-process protocols and EDN values.

## Motivation

Issue #2734 asks for a port, a fake, a local adapter and a conformance
fixture for each thing miniforge needs from its host. Key custody is need 4
of the [hosting-target contract](../architecture/hosting-target-contract.md).
Today the interface hands out the key's bytes, so a target that keeps its
key in a key service cannot take part.

## Layer

Application: a port, an adapter over the existing key file, and a test
fixture. No new component. `runtime-signing` gains a dependency on
`conformance`, the shared runner from #2952, so the four projects that
contain it do too.

## Changes in Detail

1. `interface/protocol.clj`: the `KeyCustody` protocol.
   1. `key-id`: the id of the key that signs now. It is safe to publish and
      does not change across restarts.
   2. `sign`: a byte array to `{:signature/key-id :signature/value}`.
   3. `verify`: `true`, `false`, or an anomaly when the custody cannot
      tell. Callers must test for `true`, since an anomaly is truthy.
2. `custody.clj`: a custody that signs in this process with HMAC-SHA256. It
   loads the key for each operation, so a key file opened to other users
   stops working at once.
3. `interface.clj`: `file-custody` (the local adapter), `memory-custody`
   (the fake), `run-conformance` and `access-refused`. `sign`, `signed?` and
   `load-or-create-key!` are unchanged.
4. `conformance.clj` and `conformance/checks.clj`: the fixture, five checks.
   1. `:check/sign-verify-roundtrip`: a custody and another opened after a
      restart both sign, and each verifies both signatures. The signatures
      and both custodies name the same key.
   2. `:check/false-signatures-refused`: a true signature does not verify
      for other bytes. Ten claims made from it do not verify either. In
      three, one character of the value is changed: the first, a middle one
      or the last. The rest are cut short, emptied, stripped, renamed, not
      a map, or missing.
   3. `:check/other-key-refused`: another key's signature does not verify,
      even when it claims this custody's key id. The custody that made it
      must verify it, so a broken signature proves nothing.
   4. `:check/key-export-refused` and `:check/signing-as-other-refused`: an
      attempt by another identity is refused. The target supplies how to
      attempt it.
5. `mac.clj`: the HMAC code that was in `hmac.clj`, now over bytes, so the
   custody and the existing signatures share it. It also derives key ids.
6. The hosting-target contract describes the port, its adapter and its
   limits. `fixtures.clj` holds the test helpers `interface_test.clj` used
   to define.
7. `bb.edn`, `deps.edn` and four projects list the shared runner. The CLI
   loads `runtime-signing`, so it fails to start without that.

## Design

1. The signature names its key but not its algorithm. A key has one
   algorithm, so the key id decides it. A verifier that trusted an
   algorithm named in the claim could be steered to a weaker one.
2. A key id is the first half of an HMAC over a fixed label. The easier
   option was a name in a file beside the key, which could be copied or
   edited apart from it. Half a code can never pass as a signature.
3. A check without its hook is unrun, never passed. A refusal counts only
   when the custody could sign, so a target with no key cannot pass by
   refusing everyone.
4. No check's detail holds a signature, what an export hook returned, or an
   exception's text. Conformance results become evidence, and any of those
   could quote the key.
5. The local adapter cannot refuse another process of the same user. The
   contract says so, and it qualifies a local target only.

## Testing Plan

1. `custody_test.clj`:
   1. A key of 32 zero bytes gives the code and key id that Python's `hmac`
      module computes.
   2. Opening the key file to other users after it has signed makes every
      operation an anomaly.
   3. A payload that is not a byte array is an `:invalid-input` anomaly.
   4. A sorted map with other kinds of key is a false signature. A lookup
      in one can throw.
2. `conformance_test.clj`:
   1. The key file and the in-memory key pass all five checks.
   2. Twenty-one broken targets each fail exactly the checks they should.
   3. A target with no hooks leaves three checks unrun.
   4. A target that gives up its key, or throws it, leaves no trace of it
      in the results.
3. 24 deliberate changes to the new and moved code were each caught by a
   test.
4. `interface_test.clj` passes as it was, apart from its moved helpers. It
   gains a fixed signature, also computed with Python, so signatures already
   stored keep verifying.

## Deployment Plan

Merge to main. Nothing calls the port yet, and existing signatures and the
key file are unchanged. Reverting the PR restores the previous state.

## Follow-ups

1. `execution-grant` and `effect-transaction` sign through the port, and
   the interface stops handing out key bytes.
2. The suite command (contract, "Conformance suite") runs this fixture and
   the others.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2748: the contract. #2774 and #2782: the audit sink's port and fixture,
   whose shape this follows.
3. #2269: the runtime signing key.
4. #2952: the shared runner this fixture uses. It merges first.

## Checklist

- [x] Tests written with the code
- [x] Contract updated
- [x] No new external dependency
