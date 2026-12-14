<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(runtime-signing): the custody checks need signatures that verify

## Overview

Three kinds of broken key custody passed checks they should fail. This PR
makes the conformance fixture catch them. API surface class 1: in-process
protocols and EDN values.

## Motivation

Copilot found them while reviewing #2957, which adds the fixture. That PR is
at its size limit, so the fixes are here.

1. Every check signed the same payload. A custody that kept its first
   signature and returned it for every payload passed.
2. Three checks accepted anything shaped like a signature as proof that the
   custody has a key. One that made its signatures up, and verified
   nothing, passed all three.
3. The only other payload tried against a signature was longer than the one
   signed. A custody that signed only a payload's length passed.

## Layer

Application: a test fixture in `runtime-signing`.

## Changes in Detail

1. `conformance.clj`: `:check/sign-verify-roundtrip` signs three payloads
   with each custody, and each custody verifies all six signatures.
2. `conformance/checks.clj`: `own?` is true when a custody verifies a
   signature and the signature names its key.
3. `:check/false-signatures-refused` tries a signature on a payload of the
   same length as well as on a longer one.
4. `conformance.clj`: four checks now need `own?` before a refusal counts:
   1. false signatures,
   2. the other custody in the other-key check,
   3. key export, and
   4. signing as another identity.

## Testing Plan

1. `conformance_test.clj` has three new broken custodies, one for each kind.
2. Two older broken custodies now fail four checks instead of one. Neither
   can verify its own signature, so its refusals prove nothing.
3. 20 deliberate changes to the fixture, one at a time, were each caught by a
   test.

## Deployment Plan

Merge after #2957, which this branch is based on. Nothing calls the fixture
outside tests.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2957: the key custody port and its fixture.

## Checklist

- [x] Added or updated tests.
- [x] No default behavior changes.
