<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): discovery, submit, inspect and readiness over the identity and store ports

## Overview

This PR adds the `job-service` component, the core of the hosted job service (#2508). It orchestrates the
`caller-identity` ports, a `job-store` and a catalog of published workflows into four operations: discovery,
submit, inspect and readiness. It has no HTTP layer, runner, controls or recovery. Every operation authenticates
first. The Authorizer is asked before a run is read into an answer or written. Errors are anomalies, and a refusal
a caller can act on names its job-contract error code.

## Motivation

The plan for #2508 orders the work as contract, run state, the two ports, store, service, runner, controls and
recovery, HTTP base, deployable composition, and example client. The first four have merged. This is the service. The
events operation and its cursor follow in a stacked PR, `feat/job-service-events`, to keep each PR under the
600-line budget.

## Layer

Application. One new opt-in component, `job-service`, added to the `job-service` project. Base branch: `main`.

1. Depends on, all merged: `job-contract` (#2761, #2762), `job-run` (#2784, #2785), `caller-identity` (#2754,
   #2755) and `job-store` (#2808, #2814).
2. Owning brick: the new `job-service` component. Change kind: a new component plus project composition. No other
   brick's interface changes.
3. New dependencies, all on interface namespaces: `anomaly`, `caller-identity`, `job-contract`, `job-run`,
   `job-store`, `messages`, `tenancy`. `ledger-store` is a test-only dependency, for the restart row. One library,
   `slingshot`, for `try+`.
4. Affected projects: `job-service` (alias `js`) and the development profile. No default project reaches the brick;
   the opt-in profile test checks that.

## Changes in Detail

1. `interface`: API surface class 1 (internal EDN). `service` checks its ports against `Ports` and returns a service
   map or `invalid-ports`. `workflows`, `submit!`, `inspect` and `readiness` delegate to `service`.
2. `service`: the four operations, the error mapping from store anomalies to contract codes, `receipt`, which asks
   for `:run/read` before a replay answers the stored run, and `configured`, which fills in the system clock, random
   run ids and the shipped ceilings for any port left out.
3. `access`: the acting context a request authenticates to, the scope a principal's runs live in, the Authorizer
   resource for a run, and the Authorizer call that turns a denial into `forbidden`.
4. `ceiling` and `config/job-service/ceilings.edn`: the most one job may ask for of each limit in a SubmitRequest's
   `resources`. The file is read and checked against `Ceilings` when the namespace loads. A missing or malformed file
   is a fault, not a throw, and `service` returns it when the ports carry no `:ceilings`.
5. `injected`: calls the clock, the run id source and the job store. A throw becomes a `port-failed` fault, and so
   does a clock or id source answering a value of the wrong type.
6. `refusal` and the message catalog: one message per refusal subtype, and `caught?`, the `try+` selector for what
   the service turns into a fault: anything thrown but an Error.
7. Wiring: `deps.edn` paths, the `job-service` project and its `:necessary` list, and the opt-in brick list in
   `development/test/opt_in_profile_test.clj`.

## Design Notes

1. Submit checks run in this order: authenticate, ask the Authorizer for `:run/submit` on a run the principal would
   own, read the body against /v1, check the workflow is published, check the resources against the ceilings, and
   admit through the store. Authorization comes before the body is read, so a principal that may not submit learns
   nothing about its request. A test row sends a body with a forged `role` field from a principal that may not submit;
   it answers `forbidden`, not `invalid-request`.
2. Tenant and scope come from the authenticated answer, never the body. The store scope is `[tenant-id
   principal-id]`, and the idempotency key is unique within it. The /v1 SubmitRequest is a closed schema, so a body
   naming `tenant_id` or `role` is refused as `invalid-request` rather than ignored. Either way the forged field never
   reaches a decision.
3. Replays. A retry with the same key and body answers with `created?` false. It runs authentication and the
   `:run/submit` check again, so a principal whose submit grant was withdrawn gets `forbidden`. A replay answers the
   stored run as it is now, not as admitted, so it also asks the Authorizer for `:run/read`. If that is denied, the
   answer is `{:job-service/run-id id :job-service/created? false}`: the caller created the run and needs its id
   after a lost response, but gets no field the read grant guards. A fresh create answers the admitted Job without
   the read check, since it holds only what the submit itself produced. A retry after the workflow left the catalog,
   or after a ceiling dropped below the request, is refused with `unknown-workflow` or `above-ceiling` even though the
   run exists. The store has no read by key, so the service cannot return the existing run before those checks. The
   run still answers `inspect`.
4. Catalog input schemas. `Ports` refuses a catalog entry whose `input-schema` is not empty, as `invalid-ports`.
   Workflows cannot declare inputs yet (the open item in `docs/architecture/job-service-api.md`), and `submit!`
   checks `inputs` only as a JSON object. A nonempty schema would advertise a requirement the service does not
   enforce.
5. Ports that throw. The service calls `:now`, `:run-id` and each job store operation through `injected`. Anything
   thrown but an Error (ex-info, an Exception, or any object thrown with `throw+`) becomes a `port-failed` fault, and
   so does a clock or id source answering a value that is not an `Instant` or a UUID. An anomaly a store returns passes
   through unchanged. So `workflows`, `inspect`,
   `submit!` and `readiness` answer an anomaly instead of throwing; only an Error propagates. The identity ports
   already wrap their adapters the same way.
6. Run persistence. `create-run!` returns only once the store holds the run, so a submit's answer never names a run
   the store lacks. A store that refuses the write answers `not-write-ready`. Its message says a retry with the same
   key is safe, which holds because the store admits a key once per scope.
7. Cross-tenant inspect. The service compares the run's scope tenant with the principal's tenant before it asks the
   Authorizer. A run in another tenant answers `not-found`, the same answer as an unknown id, with only the id asked
   for in its data. A same-tenant read the Authorizer denies answers `forbidden`, carrying only the decision's
   reason. Neither releases a field of the run, and a test checks both answers in full. The `caller-identity` port
   also refuses a cross-tenant allow whatever the adapter answers; the service check means the answer does not depend
   on that.
8. Discovery. The Authorizer's `Resource` names no workflow, so the service asks about `:run/submit` on a run the
   principal would own and lists the whole catalog or nothing. Per-workflow decisions wait on the `caller-identity`
   change in the follow-ups.
9. Readiness. `readiness` reads a probe run id, the zero UUID, which no random id source produces. The store is ready
   when it answers, found or `run-not-found`. The store port has no write probe, so a store that answers reads but
   refuses writes shows ready until a write fails. That write answers `not-write-ready`. Reads of persisted runs keep
   working while writes fail.
10. Ceilings. A limit above its ceiling is refused, never lowered, as the job-contract PR set out. The shipped ceilings
   are 4 cores and 8192 MiB. An operator overrides them in the EDN file or passes `:ceilings` in the ports. A limit
   left out gets no default here; applying defaults belongs to the runner, which is the first place a limit is used.
11. Errors. A refusal a caller can act on carries `:job-service/error`, the job-contract code its response sends:

   | Refusal subtype | Anomaly type | Contract code |
   |---|---|---|
   | `not-authenticated` | `:unauthorized` | `not-authenticated` |
   | `forbidden` | `:unauthorized` | `forbidden` |
   | `unsupported-version` | `:unsupported` | `unsupported` |
   | `invalid-request` | `:invalid-input` | `invalid-request` |
   | `unknown-workflow` | `:invalid-input` | `invalid-request` |
   | `above-ceiling` | `:invalid-input` | `invalid-request` |
   | `key-conflict` | `:conflict` | `key-conflict` |
   | `not-found` | `:not-found` | `not-found` |
   | `not-write-ready` | `:unavailable` | `not-write-ready` |

   Other anomalies pass through unchanged, with no `:job-service/error`: an identity adapter's fault, a store fault
   such as `history-broken`, `run-id-taken` if an injected id source repeats, or a `port-failed` fault from the clock,
   the id source or the store. The HTTP PR maps those to an `internal` code.
12. Simple versus easy. The easy option was to leave the tenant check to the Authorizer, one decision point. But then a
    cross-tenant read would answer `forbidden`, telling the caller that the run exists, and the answer would depend on
    each adapter. The service makes that comparison itself from data it already holds. Time, run ids, the catalog and
    the ceilings are ports, so the service holds no state and tests fix the clock and the ids.
13. Import graph within the component, all edges downward, no cycles:

    ```text
    interface -> service, ceiling, refusal
    service   -> access, ceiling, injected, refusal
    access    -> injected, refusal
    injected  -> refusal
    ceiling   -> refusal
    refusal   -> anomaly, messages
    ```

## Testing Plan

1. `submit_test`:
   1. A submit admits one run in the principal's own scope, at revision 0.
   2. A lost response, a retry with the JSON keys in another order, and a restarted service over the same ledger give
      one run: `created?` is true, false, false.
   3. The same key with another body is `key-conflict` and admits nothing. Another principal's same key admits its
      own run.
   4. Refused submits, in order of the checks: a forged `tenant_id`, a forged `role`, api_version 2.0, an unknown
      workflow, a limit above its ceiling, a key with a space, a principal that may not submit, the same with a forged
      `role`, and an unknown principal. Each refusal validates as a contract `ErrorBody`, and none admits a run.
   5. A store that takes no writes refuses a submit as `not-write-ready` and still answers inspect for a persisted run.
      Readiness is true over a working store, true over a read-only one, false over one that does not answer.
   6. Discovery: the whole catalog for a principal that may submit, `[]` for one that may not, `not-authenticated` for
      an unknown one.
   7. An Authenticator that throws gives `adapter-failed` from the port, not `not-authenticated`.
   8. Ports: a store that is not a JobStore, a malformed workflow descriptor, a zero ceiling, and a workflow with a
      nonempty `input-schema` are `invalid-ports`.
   9. Ceilings: a request at each ceiling is admitted. One above is refused, naming only that limit and its ceiling.
      The shipped ceilings validate and are the default. An unreadable config is `unreadable-ceilings`, an invalid
      one `invalid-ceilings`. `Ceilings` names exactly the limits the contract's `resources` takes.
   10. Replays and read: under an Authorizer that denies `:run/read`, a fresh submit answers the Job and its replay
       answers only the run id. A replay through an Authorizer that allows the read answers the run as it is now.
   11. Injected ports: a clock that throws ex-info, one called with the wrong arity (an Exception), one answering a
       string and one that throws a keyword with `throw+` are `port-failed` faults from `workflows`, `inspect` and
       `submit!`. A clock that throws an AssertionError propagates it. A run id source answering nil is a fault from
       `submit!`, the only operation that draws a run id.
   12. Store throws: a store whose create throws gives the fault from `submit!`, and one whose read throws gives it
       from `inspect` and makes `readiness` report not ready.
2. `inspect_test`, with caller-identity's conformance scenario behind its reference adapter:
   1. The owner and a principal granted reads of any run in the tenant read the run, as a valid `Job`.
   2. A same-tenant principal without that grant gets exactly the `forbidden` anomaly, with only the decision reason.
   3. A principal of another tenant gets the same answer for the run's id as for an unknown id.
   4. An unknown principal is `not-authenticated`. A malformed id is `invalid-request`.
3. Counts: 11 tests, 42 assertions, 0 failures for `job-service` (`poly test project:js brick:job-service`); poly
   check OK; the opt-in profile test 2 tests, 7 assertions; clj-kondo and stratum-lint clean.
4. Mutants: 42 of 42 caught, one per guard. A script applied each mutant, ran the two job-service test namespaces
   through the shared JVM lock, and restored the file byte-identically, checked by SHA-256. All 42 ran on 6486c313e
   after a passing baseline (11 tests, 40 assertions). 8c0970e3b then widened `refusal/caught?`; the 12 mutants of
   `injected`, `refusal` and `ceiling`, which use it, ran again on 8c0970e3b after a passing baseline (11 tests, 42
   assertions) and were caught. Rows 38 and 39 are the new `caught?` mutants. Rows 28 to 42 cover Copilot's reviews
   and the store wrapping. The REPL comment blocks do not run when a namespace loads; each block's samples were
   evaluated once to check they work.

   | # | Mutant | File | Result |
   |---|---|---|---|
   | 1 | acting: a refused caller is not reported as not-authenticated | `ai/miniforge/job_service/access.clj` | caught |
   | 2 | acting: an adapter fault is reported as not-authenticated | `ai/miniforge/job_service/access.clj` | caught |
   | 3 | allowed: a denied decision is let through | `ai/miniforge/job_service/access.clj` | caught |
   | 4 | scope: runs are scoped by tenant alone | `ai/miniforge/job_service/access.clj` | caught |
   | 5 | requested: an unsupported api_version is reported as invalid | `ai/miniforge/job_service/service.clj` | caught |
   | 6 | published: every workflow counts as published | `ai/miniforge/job_service/service.clj` | caught |
   | 7 | created: a reused key is not reported as key-conflict | `ai/miniforge/job_service/service.clj` | caught |
   | 8 | created: a key the store refuses is not reported as invalid-request | `ai/miniforge/job_service/service.clj` | caught |
   | 9 | created: a store that takes no write is not reported as not-write-ready | `ai/miniforge/job_service/service.clj` | caught |
   | 10 | visible: an unknown run is not reported as not-found | `ai/miniforge/job_service/service.clj` | caught |
   | 11 | visible: a malformed run id is not reported as invalid-request | `ai/miniforge/job_service/service.clj` | caught |
   | 12 | visible: a run in another tenant goes to the Authorizer | `ai/miniforge/job_service/service.clj` | caught |
   | 13 | workflows: a principal that may not submit sees the catalog | `ai/miniforge/job_service/service.clj` | caught |
   | 14 | submit!: no authorization | `ai/miniforge/job_service/service.clj` | caught |
   | 15 | submit!: the body is read before the Authorizer is asked | `ai/miniforge/job_service/service.clj` | caught |
   | 16 | submit!: an unpublished workflow is admitted | `ai/miniforge/job_service/service.clj` | caught |
   | 17 | inspect: no authorization | `ai/miniforge/job_service/service.clj` | caught |
   | 18 | readiness: always ready | `ai/miniforge/job_service/service.clj` | caught |
   | 19 | service: ports are not checked | `ai/miniforge/job_service/interface.clj` | caught |
   | 20 | Ports: ceilings are not checked | `ai/miniforge/job_service/interface.clj` | caught |
   | 21 | above: a limit at its ceiling is refused | `ai/miniforge/job_service/ceiling.clj` | caught |
   | 22 | above: no limit is ever refused | `ai/miniforge/job_service/ceiling.clj` | caught |
   | 23 | above: a refusal names every ceiling | `ai/miniforge/job_service/ceiling.clj` | caught |
   | 24 | checked: invalid ceilings load | `ai/miniforge/job_service/ceiling.clj` | caught |
   | 25 | read-ceilings: the file's top-level key is not read | `ai/miniforge/job_service/ceiling.clj` | caught |
   | 26 | configured: the shipped ceilings are not the default | `ai/miniforge/job_service/service.clj` | caught |
   | 27 | submit!: ceilings are not checked | `ai/miniforge/job_service/service.clj` | caught |
   | 28 | receipt: a replay is answered without the read check | `ai/miniforge/job_service/service.clj` | caught |
   | 29 | receipt: a replay denied read answers the refusal, not the run id | `ai/miniforge/job_service/service.clj` | caught |
   | 30 | acting: the clock is called unchecked | `ai/miniforge/job_service/access.clj` | caught |
   | 31 | submission: the run id source is called unchecked | `ai/miniforge/job_service/service.clj` | caught |
   | 32 | Ports: a workflow with a nonempty input schema is accepted | `ai/miniforge/job_service/interface.clj` | caught |
   | 33 | answer: a value of the wrong type is used | `ai/miniforge/job_service/injected.clj` | caught |
   | 34 | called: a throw is not caught | `ai/miniforge/job_service/injected.clj` | caught |
   | 35 | submit!: the store's create is called unwrapped | `ai/miniforge/job_service/service.clj` | caught |
   | 36 | inspect: the store's read is called unwrapped | `ai/miniforge/job_service/service.clj` | caught |
   | 37 | readiness: the store's probe read is called unwrapped | `ai/miniforge/job_service/service.clj` | caught |
   | 38 | caught?: only an Exception is caught | `ai/miniforge/job_service/refusal.clj` | caught |
   | 39 | caught?: an Error is caught too | `ai/miniforge/job_service/refusal.clj` | caught |
   | 40 | read-ceilings: an unreadable file throws | `ai/miniforge/job_service/ceiling.clj` | caught |
   | 41 | now: the clock's answer is not checked | `ai/miniforge/job_service/injected.clj` | caught |
   | 42 | run-id: the run id's answer is not checked | `ai/miniforge/job_service/injected.clj` | caught |

## Size

`bb pr-budget` counts 724 reportable lines, over the 600 ceiling. The PR opened at 566. The REPL comment blocks (18),
the fixes for Copilot's reviews (140, 98, 25 and 17, partly replacing earlier lines) and the job store wrapping (70)
brought it to 724. The commits count 123, 188, 137, 118, 0 (this doc), 18, 140, 98, 25, 0, 70, 0, 17, 0 and 0. The
events operation and its cursor already moved to their own PR.

MINIFORGE_PR_BUDGET_OVERRIDE: the 124 lines over are the REPL comment blocks rule 210 asks for, the fixes for Copilot's
reviews (a read check on replay, the input-free catalog check, checked clock and id calls, any non-Error throw caught)
and the same check on job store calls. Splitting them into a later PR would merge the replay read bypass and the
unchecked port calls first.

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project.

## Follow-ups

1. Runner PR, first item: the store must persist the submit's inputs and resources, or a hash-bound reference to them,
   at admission. Today it keeps the admission and the request digest only, so a restart or recovery cannot rerun a job.
2. Next PR, `feat/job-service-events`, stacked on this one: the events operation with `run.read`, a cursor of position
   plus history hash, `cursor-diverged` and `cursor-ahead`, and the page size in EDN. `cursor-expired` is documented as
   unreachable until retention exists.
3. A small `caller-identity` change: `Resource` gains an optional `:resource/workflow` (id plus version), the
   conformance suite gets a per-workflow allow and deny row, and the reference authorizer can grant per workflow. Then
   discovery and submit pass the workflow.
4. A write probe for readiness, for the deployable-composition PR to decide.
5. An `internal` error code in `job-contract`, in the HTTP PR, for anomalies that carry no `:job-service/error`.
6. Per-workflow input validation: once workflows declare inputs, `submit!` checks `inputs` against the
   descriptor's `input-schema`, and `Ports` accepts nonempty schemas.

## Rules Review Notes

1. Each source namespace ends with a short REPL `(comment …)` block, as `languages/clojure` (210) asks. The
   interface's block builds a service from the test fixtures' ports.
2. Catches use slingshot `try+` (211) with one predicate selector, `refusal/caught?`: anything thrown but an Error.
   A class-only `try+` with no other slingshot use is the form the rule rejects, and `catch Exception` alone would
   miss ex-info and other `throw+` objects under `try+`.
3. Test names keep the `-test` suffix and plain `testing` sentences used across those components.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Merged: `job-contract` (#2761, #2762), `job-run` (#2784, #2785), `caller-identity` (#2754, #2755), `job-store`
   (#2808) and its ledger adapter (#2814).
3. Next: `feat/job-service-events`, stacked on this PR.

## Checklist

- [x] Service core, ceilings config and tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
