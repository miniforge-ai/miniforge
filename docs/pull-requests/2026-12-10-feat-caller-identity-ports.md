<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(caller-identity): identity ports and conformance checks

## Overview

PR 3a of the plan for issue #2508, the authenticated durable pilot job API. It adds the `caller-identity`
component: two identity ports, checks on every call through them, and conformance checks that any adapter
can run. The reference adapter follows in the stacked PR on `feat/caller-identity`.

1. `Authenticator`: from a request's authentication material,
   `{:identity/caller ... :identity/tenant ... :identity/principal ...}` (a tenancy `Identity` plus the
   caller), or an anomaly.
2. `Authorizer`: from a tenancy `ActingContext`, a run action and a run (its tenant and owner),
   `{:decision/allowed? ... :decision/reason ... :decision/policy-revision ...}`, or an anomaly.

API surface class: 1 (internal EDN). No wire format, HTTP handler or request signing.

## The boundary

Miniforge does not carry a customer's organization model. It defines the two ports, the run actions
(`:run/submit`, `:run/read`, `:run/control`, `:run/approve`, `:run/accept`) and the shapes that cross the
ports, and it consumes them. Roles, groups, entitlements and how a principal maps to a tenant belong to the
identity adapter. The adapter returns the principal's tenant; miniforge takes the tenant from there and
never from the request.

## Layer

Domain. One new opt-in component, plus wiring for the opt-in `job-service` project. Base branch: `main`.

## Motivation

The hosted job service must take tenant and permissions from the server, never from the request. A consuming
application already has its own identity model, and miniforge should not copy it. Ports with checked inputs
and outputs let that application plug its model in, while miniforge keeps the guarantees it relies on:

1. the tenant comes from the principal, not the request;
2. a refusal is data, never a throw;
3. each decision names the policy revision that made it, so a later approval bound to an older revision can
   be refused as stale.

The conformance checks live in `src`, not `test`, because adapter owners outside this repo must run them.

## Changes in Detail

1. Ports, in `components/caller-identity`:
   1. `interface/protocol.clj`: the `Authenticator` and `Authorizer` protocols, which adapters implement.
   2. `schema.clj`: the run actions and the closed schemas for the authenticated answer, the run acted on
      and a decision. Authentication material is an open map that must assert `:material/principal-id`;
      each adapter adds and checks its own keys. The authenticated answer is a tenancy `Identity` plus
      `:identity/caller`, so `tenancy/establish-acting` takes it as is. A decision's revision is a
      `PolicyRevision`. It is opaque to miniforge, so an adapter may name its policy with a content hash, a
      bundle version or an etag. It must be visible ASCII, 1 to 256 characters, because the job API echoes
      it on the wire, binds approvals to it and logs it. `max-policy-revision-length` names the bound.
   3. `port.clj`: checks inputs before the adapter is called and outputs after. An authentication answer
      must be for the principal the material asserted, and that principal's own tenant. A decision that
      allows an action on another tenant's run, or names a revision that is not a `PolicyRevision`, is
      refused, whatever the adapter says. An adapter that throws
      an exception, or returns a value outside the contract, gives an anomaly; a JVM `Error` propagates.
   4. `refusal.clj` and `resources/config/caller-identity/messages/system.edn`: anomalies with catalog
      messages.
   5. `interface.clj`: `actions`, `PolicyRevision`, `authenticate`, `authorize`, `conformance-scenario` and
      `check-adapter`.
2. Conformance checks:
   1. `conformance_scenario.clj`: a two-tenant world as data (tenants, members with their grants on their
      own runs and on any run in their tenant, and the principals each caller acts for), and helpers to
      authenticate an actor and name a run.
   2. `conformance.clj`: `check-adapter` runs every check against the adapter a harness builds and returns
      a vector of `{:check/id kw :check/passed? b :check/expected x :check/actual y}`. It uses no
      `clojure.test`. The 28 checks:
      1. four logins every adapter refuses;
      2. the same refusal, compared by anomaly type and subtype, for a principal that does not exist and for
         one in another tenant;
      3. a delegated login in each tenant, which must name both the principal's tenant and the caller;
      4. 15 authorization decisions, which allow and deny each run action at least once: dave may accept his
         own run, alice may not accept hers, and carol, with no submit grant, may not submit;
      5. a revision stable for the same scenario, and four edits that each move only the edited tenant's
         revision. Both tenants must have a revision before and after each edit;
      6. a revision stable across calls on one adapter with no edit. One long-lived adapter answers an
         approval and the later acceptance, and approvals bind to the revision. Each tenant is called for
         every action, acceptance included. Each tenant's first and last calls are the same call, with other
         actions, runs, actors and the other tenant's calls between, and every call in a tenant must name the
         same revision. An anomaly fails the check.
3. Opt-in wiring, following `projects/agent-environments`:
   1. `workspace.edn`: a `job-service` project entry.
   2. `projects/job-service/deps.edn`: new. It lists `caller-identity` and the bricks it uses, because the
      project has no base yet.
   3. Root `deps.edn`: the component's src, resources and test paths.
   4. `development/test/opt_in_profile_test.clj`: a list of opt-in projects, with `caller-identity` as an
      opt-in brick, so no default project may reach it.

## Running the conformance checks against an adapter

An adapter in another project depends on the component with `:local/root`, pointing at
`components/caller-identity` in a miniforge checkout. The component's own `deps.edn` brings in the bricks it
uses the same way.

```clojure
;; deps.edn of the adapter's project
{:aliases {:test {:extra-deps {ai.miniforge/caller-identity
                               {:local/root "/path/to/miniforge/components/caller-identity"}}}}}
```

This `:local/root` recipe is the verified one: `check-adapter` was run from a directory outside the repo with
only this dependency. A git-dependency recipe has not been tried.

The adapter's test then runs:

```clojure
(require '[ai.miniforge.caller-identity.interface :as ci])

(deftest my-adapter-conforms
  (is (= [] (remove :check/passed?
                    (ci/check-adapter {:build    my-adapter-from-scenario
                                       :material my-material})))))
```

1. `:build` receives `ci/conformance-scenario` and returns one value that implements both protocols in
   `ai.miniforge.caller-identity.interface.protocol`. It translates the scenario into the adapter's own
   model.
2. `:material` receives a caller id and a principal id, and returns the material that caller sends when it
   asserts that principal. The material must carry `:material/principal-id`.
3. A failing check names itself in `:check/id`; `:check/expected` and `:check/actual` show what differed.

## Testing Plan

1. Port tests, with stub adapters: invalid material and an invalid action; an answer for another principal,
   placing the principal in another tenant, missing the caller, or not a map; a decision without its revision,
   or allowing an action on another tenant's run; a thrown ex-info or exception; a value that is not an
   adapter; an adapter's anomaly passed through as is; a revision of 257 characters, with a space, a control
   character or a trailing newline, or empty (refused), and one of 256 characters spanning `!` to `~` or a
   64-character hex hash (passed).
2. Conformance tests, with stub adapters:
   1. every check is a map with the four keys, and the 28 check ids are distinct;
   2. every run action is both allowed and denied by some check;
   3. an adapter that refuses every call passes only the five refusal checks;
   4. an adapter that authenticates any principal as app-a's and allows every action fails the refusal
      checks, the tenant-b login check and every check where the action must be denied;
   5. one that also authenticates a principal that does not exist fails the same-refusal check too, which
      passes only when both logins are refused with the same anomaly type and subtype;
   6. one that answers app-b's login as app-a's fails the tenant-b login check;
   7. one that allows only acceptance fails the check that alice may not accept her run, and passes the
      check that dave may accept his;
   8. one that refuses a principal that does not exist as not found and a known one as unauthorized, both
      without a subtype, fails the same-refusal check;
   9. one that fails authorization in each tenant whose part of the scenario was edited fails every revision
      edit check;
   10. one whose revision is a hash of the acting tenant's part of the scenario passes the four edit checks,
       and otherwise passes exactly what the permissive stub passes;
   11. one whose revision counts its own calls passes exactly what the permissive stub passes, except the
       across-calls check;
   12. one whose revision differs only for acceptance does the same.
3. `port-test`, `conformance-test` and `opt-in-profile-test`: 7 tests, 50 assertions, 0 failures.
4. Mutation check: 29 mutants, each removing or bypassing one guard in the schema or the port, or one
   comparison in the conformance library. Every mutant made at least one test fail. They include one per
   review fix that restores the old check: the tenant-only login compare, the scenario without acceptance rows
   or a submit denial, the subtype-only refusal signature, edit checks that take a missing revision as a
   change, and the older subtype-only same-refusal check. Four loosen the revision: `NonBlank` in its place,
   `$` for `\z`, a 257-character bound, and a space let into the character class. The mutant that counts every
   tenant as moved by an edit survived until the hash-revision stub; that stub's test now fails on it. Four
   weaken the across-calls check: dropping it, taking an anomaly as a revision, comparing each call's revision
   with itself, and calling no submit or acceptance.
5. clj-kondo and stratum-lint are clean on the changed files.

## Deployment Plan

None. The component is opt-in: no default project includes it, and nothing calls it yet. The stacked PR adds
the reference adapter; PR 4 adds signed-request authentication as an adapter concern; later PRs call the
ports from the job service.

## Related Issues/PRs

1. Issue #2508: authenticated durable pilot job API.
2. Stacked on this PR: `feat/caller-identity`, the reference adapter, which runs the conformance checks.
3. The plan's `job-contract` PR also creates `projects/job-service/deps.edn` and edits `workspace.edn`, root
   `deps.edn` and `opt_in_profile_test.clj`. Whichever merges second unites the brick and path lists.

## Checklist

- [x] Ports defined as protocols, with inputs and outputs checked
- [x] Miniforge's own run actions; no role, group or entitlement model
- [x] Conformance checks in `src`, returning data, usable from outside this repo
- [x] Refusal tests checked against mutants
- [ ] Copilot review addressed
