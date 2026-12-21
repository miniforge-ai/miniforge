<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(job-service): a denied submit answers as an unpublished workflow

## Overview

A submit the Authorizer denies now gets the same refusal as a submit naming a workflow the catalog does not
publish: `unknown-workflow`, code `invalid-request`, carrying only the workflow asked for. The Authorizer is asked
before the catalog is checked. No refusal carries the Authorizer's `:decision/reason` any more; the reason goes to
a new optional port, `:refusal-log`, so it stays on the server (#2508).

## Motivation

A security review of main found two leaks in `submit!`:

1. It checked the catalog before the Authorizer. Discovery lists only the workflows a caller may submit, but a
   caller without a grant could probe `submit!` to learn whether a hidden workflow id exists: `unknown-workflow`
   meant it did not, `forbidden` meant it did.
2. `access/allowed` put the decision's reason in the `forbidden` refusal's data, so policy detail reached
   in-process callers.

Reads already collapse a denial into `not-found` (#2823, design note 3). This PR does the same for submit. It
reverses #2823's design note 4, which kept `forbidden` with its reason on submit.

## Layer

Application: `job-service` only. Base branch: `main`. No new dependencies.

1. Owning brick: `job-service`.
2. Affected projects: `job-service` (alias `js`) and the development profile.

## Changes in Detail

1. `access`: a denial is `forbidden` with no data but its code, on two paths.
   1. `allowed`, for an action the caller asked for (submit, inspect, events): before returning the refusal it calls
      the `:refusal-log` port with `{:refusal/action :refusal/acting :refusal/resource :refusal/decision}`, through
      `injected/called`, so a log that throws changes nothing. The record holds no request body.
   2. `permitted`, the same decision without the log, for checks the caller did not ask for: discovery's filter and
      a replay's read check.
2. `service/submittable` replaces `published`. It asks the Authorizer for `:run/submit` first, then checks the
   catalog. A denial and an unpublished workflow both answer `unknown-workflow` with `{:workflow w}`. An Authorizer
   fault passes through. `submit!` calls it in place of the two old steps; `ceiling/above` still comes after.
3. `service/configured`: `:refusal-log` defaults to a function that keeps nothing.
4. `interface`: `ports-schema` takes an optional `:refusal-log` function. The `submit!` docstring states the new
   order and drops `forbidden` from its refusals.
5. Message for `unknown-workflow`: "The request names a workflow this service does not publish, or one this
   principal may not submit".
6. `docs/architecture/job-service-api.md`: a denied submit answers as an unpublished workflow, the Authorizer is
   asked first, and a denial's reason stays on the server.

## Design Notes

1. Equal as values. For bob, whose grants do not cover deploy, a submit of deploy on a catalog that publishes it,
   one that does not, and one that does not under an Authorizer that allows everything give the same anomaly, every
   key but `:anomaly/at`, the instant each was made.
2. Order. The Authorizer is asked for unpublished ids too, so both paths cost one Authorizer call and log one
   record. The ceiling check still comes after both, so a denied or unpublished workflow asking for too much gets
   `unknown-workflow`, not `above-ceiling`.

   Known limit: the equality holds only while the Authorizer answers. An Authorizer fault is the submit's answer on
   both paths, since a fault is not a decision, and a test pins that. The Authorizer never sees the catalog, but an
   adapter whose policy engine faults on workflow ids it does not know, and knows only the published ones, would
   fault for an unpublished id and refuse a hidden one. That is the same limit #2823 records for reads. The HTTP base,
   next in this stack, answers every fault as `internal` with a fixed message, so the exception text an
   `adapter-failed` fault carries will not reach a remote caller; it does reach an in-process caller, as it did
   before this PR.
3. Where the reason goes. No refusal or audit record exists for refusals in the job service, and it has no logger.
   A port keeps the reason out of every answer without adding a logging dependency to the application brick. The
   deployable composition PR wires `:refusal-log` to a log line; until then the reason is not kept anywhere.
   Only a refusal of what the caller asked for is logged. Discovery asks the Authorizer once per published
   workflow, so logging its filter would let any authenticated caller write one record per catalog entry with each
   `GET /v1/workflows`, none of them a refusal of anything the caller tried. A replay's read check decides only
   whether the answer holds the Job or the run id, and logs nothing either.
4. `forbidden` is no longer an answer of any job-service operation: discovery drops denied entries, reads answer
   `not-found`, the replay receipt answers the run id only, and submit answers `unknown-workflow`. The code stays in
   `job-contract` for the controls PR, where a caller that may read a run but not control it can be told so. The
   HTTP base maps no route to 403 until then.

## Testing Plan

1. `submit_test`:
   1. `hidden-workflow-test`: the three refusals of design note 1 are equal as values, `:invalid-input`
      `unknown-workflow`. The refusal carries only
      `{:workflow {:id "deploy" :version "2.0.0"} :job-service/error :invalid-request}`. The refusal log receives
      two records, one per Authorizer call, each with bob's id, deploy and `:denied/workflow-not-granted`, so the
      Authorizer was asked for the unpublished id too. A refusal log that throws leaves the refusal unchanged.
   2. `adapter-fault-test`: an Authorizer that throws gives `adapter-failed` for a submit of a published workflow
      and of an unpublished one.
   3. `no-reason-reaches-a-caller-test`: with `:run/submit` and then `:run/read` denied, discovery, two submits,
      `inspect` and `events` for alice, bob, carol and erin give no answer whose printed form holds
      `:decision/reason`. A `forbidden` from `access/allowed` or `access/permitted` holds only its code.
   4. `refused-submit-test`: carol's submit and bob's deploy submit are `unknown-workflow`, not `forbidden`. An
      unpublished workflow and carol's submit, each asking above the cpu ceiling, are `unknown-workflow`, not
      `above-ceiling`.
   5. `ports-test`: a refusal log that is not a function is `invalid-ports`.
   6. `refusal-log-test`: discovery by carol, who may submit nothing, logs nothing; her refused submit logs one
      record; alice's replay under an Authorizer that denies reads answers the run id and logs nothing; bob's
      refused inspect and events of alice's run log one `:run/read` record each; an Authorizer that fails logs
      nothing.
2. Counts: 20 tests, 85 assertions, 0 failures across `submit_test`, `inspect_test` and `events_test`, the whole
   job-service test suite, run as the mutant runner's baseline through the shared lock.
3. Mutants: 18 of 18 caught. A script applies each mutant, reloads the job-service namespaces, runs
   `submit_test`, `inspect_test` and `events_test` in one JVM through the shared lock, and restores the file
   byte-identically (checked by SHA-256), after a baseline with no failures. Mutant 1 restores the old order and
   fails `hidden-workflow-test`. Mutants 10 to 12 were added after the pre-push review found the fault branch and
   the ceiling order untested; mutants 13 to 15 with the change that keeps discovery and replays out of the log;
   mutants 16 to 18 after the second review found read logging, fault logging and the refusal's type untested.
   The tests that catch them came with them. Files are under
   `components/job-service/src/ai/miniforge/job_service/`.

   | # | Mutant | File | Result |
   |---|---|---|---|
   | 1 | submittable: the catalog is checked before the Authorizer, and a denial is forbidden (the old order) | `service.clj` | caught |
   | 2 | submittable: a denial passes through as forbidden | `service.clj` | caught |
   | 3 | submittable: an unpublished workflow the Authorizer allows is admitted | `service.clj` | caught |
   | 4 | submittable: the refusal names the catalog's first workflow, not the one asked for | `service.clj` | caught |
   | 5 | allowed: forbidden carries the decision's reason again | `access.clj` | caught |
   | 6 | allowed: the refusal log is not called | `access.clj` | caught |
   | 7 | allowed: the refusal log's record has no decision | `access.clj` | caught |
   | 8 | allowed: a throwing refusal log is not contained | `access.clj` | caught |
   | 9 | ports-schema: the refusal log may be any value | `interface.clj` | caught |
   | 10 | submittable: an Authorizer fault answers unknown-workflow | `service.clj` | caught |
   | 11 | submittable: no fault branch, so a fault on a published workflow passes and on an unpublished one is unknown | `service.clj` | caught |
   | 12 | submit!: the ceilings are checked before the Authorizer and the catalog | `service.clj` | caught |
   | 13 | usable: discovery logs each workflow the Authorizer refuses again | `service.clj` | caught |
   | 14 | receipt: a replay's read check logs its refusal | `service.clj` | caught |
   | 15 | allowed: an allowed decision is logged as a refusal too | `access.clj` | caught |
   | 16 | visible: a refused read is not logged | `service.clj` | caught |
   | 17 | allowed: an Authorizer fault is logged as a refusal | `access.clj` | caught |
   | 18 | submittable: the refusal's type is unauthorized | `service.clj` | caught |

## Size

212 reportable lines of 600 (`bb pr-budget`). Commits: 152, then the doc's size, then 90 for the change that keeps
discovery and replays out of the refusal log, each under 200 (`bb commit-budget`).

## Deployment Plan

Nothing deploys. The brick is reached only through the opt-in `job-service` project.

## Follow-ups

1. Composition PR: wire `:refusal-log` to the service's log, at info level, with no request body.

## Rules Review Notes

1. Exceptions as data (005, 211): no new catch. The refusal log is called through `injected/called`, whose
   existing slingshot `try+` turns an exception into a fault anomaly; `allowed` drops that anomaly, so the log
   cannot change an answer. An Error propagates, as from every port.
2. Validation at boundaries (004): `:refusal-log` is checked once, in `ports-schema` at `service`. `submittable`
   adds no validation.
3. No dead code (008): `published` is removed; `submittable` replaces it. The `forbidden` subtype stays because
   `visible`, `receipt` and `usable` branch on it.
4. Localization (050): the changed `unknown-workflow` text is in the system catalog. No new message.
5. Stratified design (210): `submittable` is layer 0 like `published` was; `service.clj` keeps three layers.
6. Tests with code (716): every changed branch has a test and a mutant above.
7. Documentation (600): the ADR states the new rule; the history of the old one is in this doc, not the source.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Reverses #2823's design note 4.

## Checklist

- [x] Authorizer before catalog; one refusal for denied and unpublished
- [x] No reason in any refusal; reason to the refusal log
- [ ] CI green, Copilot threads resolved, squash-merged
