<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment): a run may ask for a namespace key, if its grant allows one

## Overview

For issue #2511, PR 4a of three. A request may now ask for a namespace key, an identity that can
deploy only into the environment's own namespace. The provision grant decides per run whether the
request gets one, and keys are off by default. This PR is the contract only. No provider offers a key
yet, so every keyed request is refused at preflight. PR 4b installs the policies that confine a key,
and PR 4c has the Kubernetes provider issue one.

## Layer

Application: the agent-environment contract and its admission rules. Base branch: `main`.

## Motivation

The boundary decision on #2511 gives each run an isolated room, a key that opens only that room, and
a judge. The repository brings its own stack and tool, such as Tilt, Helm or Skaffold, and that tool
needs an identity to create its objects in the room. Policy decides per run whether it gets one, and
the answer is no unless policy says yes. The controller already checks a provision grant at acquire
and again at each exec, copy, export and judge. That grant is where the decision goes.

## Changes in Detail

1. `schema`:
   1. `Request` gains an optional `:environment/namespace-key?` boolean. Absent means no key. Every
      existing request keeps its shape and its digest.
   2. `Capabilities` gains an optional `:capabilities/namespace-key?`. Absent means the provider
      cannot give an environment a key.
2. `admission`:
   1. `provision-usage` carries `:environment/namespace-key?` in the effect scope when the request
      names it. Scope containment then makes a grant whose scope binds the key to true admit only
      requests that ask for one, at acquire and at every recheck.
   2. `grant-refusal` refuses a request asking for a key, `namespace-key-ungranted`, when the
      grant's scope does not bind `:environment/namespace-key? true`. Containment alone would let a
      grant without that binding admit a request that adds it. The check comes after the grant's
      own liveness, scope and ceilings, so an inactive grant is still reported as inactive.
   3. `capability-failures` adds `namespace-key-unavailable` when the request asks for a key and the
      provider does not declare `:capabilities/namespace-key? true`.
3. `lifecycle/acquire!` and `lifecycle/support`: acquire now decides from the grant authority's own
   record (`:current-grant`) of the grant whose id the caller presents, for every request, keyed or
   not. The copy presented only names the grant. A copy with a broader scope, or with the key
   binding added, gains nothing. The lookup can block, so the clock is read once after it, and both
   the request's expiry and the record are judged at that instant: a request or grant that expires
   while the authority answers is refused, the request with `request-expired` as before the lookup.
   With no record the acquire is refused with `grant-absent`; with the authority unreadable, with
   `grant-unavailable`. `live-grant` now takes a grant id rather than a ledger entry, so acquire can
   use it before an entry exists. Every production caller already gives the controller an
   authority: `create-controller` requires `:current-grant`, and no code outside tests calls
   `acquire!` yet.
4. `refusal` and the system message catalog: `namespace-key-ungranted` is an `:unauthorized`
   refusal; `namespace-key-unavailable` is `:unsupported`, as the other capability failures are.
5. `interface/acquire!`: the docstring states that the record decides, and the key's two
   conditions.

## Design Notes

1. Who decides. The grant authority's record (`:current-grant`) decides, at acquire and at every
   exec, copy, export and judge. The repository, the run's command
   and the provider decide nothing. A grant whose scope binds the key is the per-run policy
   decision. No issuance policy in `execution-grant` binds it today, so no run gets a key until a
   policy is written to issue one.
2. The flag is a boolean, not a profile. The key's rights are one fixed set, defined in PR 4b. A
   second set would be a new decision, not a new value of this one.
3. A request that sets the flag to `false` is treated as one that leaves it out: no key, admitted
   under a grant without the binding, refused under a grant that binds it to true.

## Known Limits

1. The request and grant are judged after the authority lookup, not again after it. The provider's
   preflight probe can block for several provider commands, each up to the provider's command
   timeout; a reconcile decision then observes and may deprovision an old environment; then the
   provider provisions. A grant revoked, or a request or grant that expires, in that window still
   yields an environment, keyed or not. The next exec, copy or judge refuses it, since those check
   both the request's expiry and the grant's record. Readiness checks only the expiry, export only
   the record, and artifacts, cancel and release neither, so an expired environment can still be
   cleaned up. The caller's identity is compared by id and cannot go stale, the reservation is made
   after these checks, and grant ceilings are judged with the record.
2. A revoked grant refuses new calls but does not release the environment. PR 4c deletes a keyed
   environment's key binding as soon as a call or recheck finds its grant revoked.
3. Delegated grants are refused today, because acquire and the rechecks authorize with no ancestor
   lookup. `execution-grant` lets a child grant add scope keys, which it treats as narrowing. A
   child that adds this binding would widen authority instead. This becomes real if delegated
   provision grants are ever admitted; adding this binding must then count as widening.

## Testing Plan

1. `admission_test`:
   1. A keyed request under a grant that binds the key is admitted. Under a grant without the
      binding it is refused with `namespace-key-ungranted`. Under a grant that binds it to false,
      it is refused as a scope mismatch, and `key-ungranted?` holds on its own.
   2. A grant binding the key refuses a request without it, or with it false, as a scope mismatch.
      A request with it false is admitted under a plain grant.
   3. Capability failures name `namespace-key-unavailable` only for a keyed request to a provider
      that does not declare keys.
2. `namespace_key_test`, through the controller with the fake provider:
   1. A keyed request under a binding grant, on a provider that offers keys, is acquired with the
      flag in the admitted request. An exec then passes the grant's recheck, and release is applied.
   2. Under a grant without the binding, the acquire is refused, receipted as refused, and nothing
      is provisioned.
   3. A grant that binds the key refuses a request without it, and nothing is provisioned.
   4. On a provider without keys, preflight names `namespace-key-unavailable`, and the acquire is
      refused as `preflight-failed` with nothing provisioned.
3. `schema_test`: the request flag is valid absent, true or false, and invalid as a string or nil.
   The capability is valid absent or true, and invalid as a string.
4. `namespace_key_test`, the authority's record:
   1. An unkeyed request for another run, under a copy whose scope covers every run while the
      record names one, is refused as a scope mismatch. A copy altered to bind the key, whose record
      does not, is refused with `namespace-key-ungranted`. A live copy of a revoked record is
      refused as inactive, and a copy naming the caller of a record issued to a colleague as the
      wrong principal. With the authority unreadable the acquire is refused with
      `grant-unavailable`, and with no record with `grant-absent`. Each refusal is receipted, and
      nothing is provisioned.
   2. Under a clock the authority lookup moves 120 s on: a grant that expires during the lookup is
      refused as inactive, and a request that expires during it, under a grant that does not, is
      refused with `request-expired`, with nothing claimed in the ledger and nothing provisioned.
   3. After a keyed acquire, the authority's record loses the binding. The next exec is refused
      with `namespace-key-ungranted`.
5. Brick suites: `clojure -M:poly test brick:agent-environment:agent-worker`, 36 namespaces, all
   passing. `claim_test` counts the clock reads an acquire makes before its dispatch check; it now
   counts three, the grant record's read being the new one.
6. Mutants. Each one changes one decision, reloads the namespace and anything that copies its
   values, and runs the tests above. All nineteen fail at least one test, and the unchanged code
   passes them all:
   1. `key-ungranted?` always false;
   2. the `namespace-key-ungranted` branch removed from `grant-refusal`;
   3. `provision-usage` leaving the flag out of the scope;
   4. the capability check removed;
   5. a request with the flag false counted as asking;
   6. a grant binding the key to any value counted as allowing it;
   7. the request schema accepting any value for the flag;
   8. the capability schema accepting any value;
   9. acquire checking the copy presented instead of the authority's record;
   10. acquire reading the record only for a keyed request, and checking the copy otherwise;
   11. acquire's branch for an unreadable authority removed;
   12. a provider declaring the capability false counted as offering keys;
   13. a grant binding the key to any truthy value counted as allowing it;
   14. the capability schema accepting only true;
   15. a provider declaring the capability with any truthy value counted as offering keys;
   16. the record judged at the time read before the lookup;
   17. an unreadable authority at acquire returned without a receipt;
   18. the record's principal and revocation taken from the copy presented;
   19. the request's expiry not checked again after the lookup.

   The first run reported mutants 6 and 7 as surviving. Mutant 7 survived because the harness
   reloaded `schema` but not `interface`, which copies `Request` at load. The harness now reloads
   it. Mutant 6 is masked in `grant-refusal`, where scope containment refuses a false binding
   first, so the test now checks `key-ungranted?` itself. Mutant 8 was added then. Mutants 12 to 14
   came from an independent review, which found them surviving; the tests now cover them.
   Mutant 10 is the keyed-only check this PR first had. Mutants 15 to 18 came from a second
   independent review, which found them surviving; the tests now cover them. Mutant 19 came from a
   review comment on the PR.

## Deployment Plan

No configuration or data change. Existing requests and grants behave as before. No provider declares
the capability, so keyed requests are refused until PR 4c.

## Related Issues/PRs

1. #2511, the boundary decision of 2026-12-10, PR 4 of its plan.
2. PR 4b: the key's ClusterRole and the room policies that confine it, on every room.
3. PR 4c: the Kubernetes provider issues the key as a projected token in the workload pod.

## Checklist

- [x] Request and capability schemas
- [x] Admission and preflight rules
- [x] Refusal types and messages
- [x] Unit and controller tests
- [x] Mutants
