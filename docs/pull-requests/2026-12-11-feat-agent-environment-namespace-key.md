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
3. `lifecycle/acquire!` and `lifecycle/support`: for a request asking for a key, acquire also reads
   the grant authority's own record of the presented grant's id (`:current-grant`) and runs the same
   grant check on it. A caller that presents a copy with the binding added is refused with
   `namespace-key-ungranted`, and an unreadable authority with `grant-unavailable`. `live-grant`
   now takes a grant id rather than a ledger entry, so acquire can use it before an entry exists.
4. `refusal` and the system message catalog: `namespace-key-ungranted` is an `:unauthorized`
   refusal; `namespace-key-unavailable` is `:unsupported`, as the other capability failures are.
5. `interface/acquire!`: the docstring states the two conditions.

## Design Notes

1. Who decides. The grant authority's record (`:current-grant`) decides. Acquire checks the grant
   its caller presents, and for a keyed request also the authority's record of that grant. Every
   exec, copy, export and judge rechecks the authority's record. The repository, the run's command
   and the provider decide nothing. A grant whose scope binds the key is the per-run policy
   decision. No issuance policy in `execution-grant` binds it today, so no run gets a key until a
   policy is written to issue one.
2. The flag is a boolean, not a profile. The key's rights are one fixed set, defined in PR 4b. A
   second set would be a new decision, not a new value of this one.
3. A request that sets the flag to `false` is treated as one that leaves it out: no key, admitted
   under a grant without the binding, refused under a grant that binds it to true.

## Known Limits

1. For a request without a key, acquire still checks only the grant its caller presents; the
   authority is read first at the next exec, copy, export or judge. This PR closes that gap for
   keyed requests only. Closing it for every request changes existing behavior and is a separate
   change.
2. The grant is checked when acquire starts, not again just before the provider provisions. A
   grant revoked in that window still yields an environment, keyed or not. The next call refuses.
3. A revoked grant refuses new calls but does not release the environment. Once PR 4c issues keys,
   a key already in a workload pod lasts until release or the environment's expiry. PR 4c records
   how the key stops working.
4. Delegated grants are refused today. `execution-grant` lets a child grant add scope keys, which it
   treats as narrowing. A child that adds this binding would widen authority instead, so if
   delegated provision grants are ever admitted, adding this binding must count as widening.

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
   1. A grant altered to bind the key, whose record in the authority does not, is refused with
      `namespace-key-ungranted`, and nothing is provisioned. With the authority unreadable, the
      acquire is refused with `grant-unavailable`.
   2. After a keyed acquire, the authority's record loses the binding. The next exec is refused
      with `namespace-key-ungranted`.
5. Brick suite: `clojure -M:poly test brick:agent-environment`, 32 namespaces, all passing.
6. Mutants. Each one changes one decision, reloads the namespace and anything that copies its
   values, and runs the tests above. All thirteen fail at least one test, and the unchanged code
   passes them all:
   1. `key-ungranted?` always false;
   2. the `namespace-key-ungranted` branch removed from `grant-refusal`;
   3. `provision-usage` leaving the flag out of the scope;
   4. the capability check removed;
   5. a request with the flag false counted as asking;
   6. a grant binding the key to any value counted as allowing it;
   7. the request schema accepting any value for the flag;
   8. the capability schema accepting any value;
   9. acquire not reading the authority's record for a keyed request;
   10. acquire's branch for an unreadable authority removed;
   11. a provider declaring the capability false counted as offering keys;
   12. a grant binding the key to any truthy value counted as allowing it;
   13. the capability schema accepting only true.

   The first run reported mutants 6 and 7 as surviving. Mutant 7 survived because the harness
   reloaded `schema` but not `interface`, which copies `Request` at load. The harness now reloads
   it. Mutant 6 is masked in `grant-refusal`, where scope containment refuses a false binding
   first, so the test now checks `key-ungranted?` itself. Mutant 8 was added then. Mutants 11 to 13
   came from an independent review, which found them surviving; the tests now cover them.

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
