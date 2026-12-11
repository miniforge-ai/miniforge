<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(caller-identity): scope run actions to a workflow

## Overview

This PR scopes every run action to the workflow the run runs (#2508). The Authorizer's `Resource` now carries
`:resource/workflow`, the workflow by id and version, and the port refuses a resource without it. The reference
adapter grants per workflow, and the conformance suite checks it. The job service names the workflow on every call:
discovery lists only the workflows the caller may submit, a submit is decided on its own workflow, and a read on the
stored run's. A read the Authorizer denies now answers `not-found`, the same as an unknown id.

## Motivation

The boundary decision on #2508 has discovery list "the workflows the caller may run". Until now the Authorizer's
resource named no workflow, so the service decided for the whole catalog at once: a principal could submit every
published workflow or none. #2821's follow-up 3 planned this change.

## Layer

Port plus its one consumer: `caller-identity` (the identity ports, their reference adapter and conformance suite) and
`job-service` (application). They change together because the new key is required: `job-service` is its only caller,
and a `caller-identity` change alone would leave every `job-service` call refused. Base branch:
`feat/job-service-events` (#2822); retargeted to `main` once #2822 merges.

1. Owning bricks: `caller-identity`, `job-service`. No new dependencies.
2. Affected projects: `job-service` (alias `js`) and the development profile.

## Changes in Detail

1. `caller-identity` `schema`: `WorkflowRef`, closed, `{:workflow/id :workflow/version}`, both non-blank. `Resource`
   requires `:resource/workflow`.
2. `caller-identity` reference adapter:
   1. `directory`: each member requires `:member/workflows`, the workflow ids its grants cover, every version.
   2. `adapter`: a grant holds only on runs of those workflows, tenant-wide grants included. The denial reason is
      `:denied/workflow-not-granted`, checked after the tenant and before the action.
   3. `revision`: a tenant's policy revision hashes `:member/workflows` too, under scheme v2.
3. `caller-identity` conformance:
   1. The scenario adds a second workflow, deploy. alice's grants cover it; everyone else's cover implement only.
      `run` takes a workflow id, implement when left out.
   2. `workflow-decisions`: alice may submit deploy, bob may not, and carol's tenant-wide read does not reach alice's
      deploy run. The existing rows run on implement and keep their check ids.
   3. A revision edit, `:revision/workflow-grant-edit`, that must move tenant-a's revision only.
4. `job-service` `access`: `own-run` takes the workflow, `run-in` takes the stored run and names its admitted
   workflow, and `workflow-ref` turns a job-contract workflow into caller-identity's form.
5. `job-service` `service`:
   1. `workflows`: one `:run/submit` decision per catalog entry, through `usable`; a denied entry is left out, and an
      Authorizer fault on any entry is the answer.
   2. `submit!`: authenticate, read the body, check the workflow is published, then decide `:run/submit` on a run of
      that workflow. The replay receipt's read check names the stored run's workflow.
   3. `visible`: after the tenant check, asks the Authorizer for `:run/read`; a denial answers `not-found`.
      `readable` is now `visible` over the store read.
6. `job-service` `interface`: docstrings for the new behavior; `Ports` caps the catalog at `max-workflows`, 100.
7. `docs/architecture/job-service-api.md`: the Authorizer decides on a run of one workflow, discovery lists the
   workflows the caller may submit, and a denied read answers as an unknown id does.
8. A REPL `(comment …)` block at the end of each of the seven `caller-identity` namespaces this PR changes.

## Design Notes

1. Required, not optional. #2821's follow-up 3 said the workflow would be optional. It is required instead: every
   run action is on a run of some workflow, and with an optional key a call site that forgot it would be decided
   for every workflow at once. Required, a missing workflow is `invalid-input` at the port.
2. Where the workflow comes from. Never from a request field on an existing run. Discovery takes it from the
   catalog. A submit takes it from the request, only after `published` matched it to the catalog. Every other action
   takes it from the stored run's `:run/workflow`, written at admission. Identity is unchanged: tenant and principal
   come from the Authenticator's answer, and a body field naming a tenant, role or grant is refused.
3. Denied reads answer `not-found`. The Authorizer's reason is the adapter's own, so the service cannot tell a missing
   workflow grant from any other denial. To keep a missing workflow grant from showing that a run exists, every
   denied read answers exactly what an unknown id answers, carrying only the id asked for. This supersedes #2821's
   design note 7 and #2822's design note 4, where a same-tenant denial answered `forbidden`. A test compares the two
   anomalies as whole values, every key but `:anomaly/at`, the instant each was made. The tenant check still comes
   first, so another tenant's run never reaches the Authorizer; a test shows that under an Authorizer that would
   allow the read. The replay receipt keeps its id-only answer when the read is denied: the caller created that run.
4. Submit answers `forbidden` for a published workflow outside the caller's grants, with the decision's reason. The
   catalog is one list per deployment, not tenant data, so this shows only that the workflow is published, and the
   reason tells the caller which grant is missing. Discovery leaves such a workflow out, as it lists what the caller
   can use.
5. Submit check order. The decision needs the workflow, so the body is read first. Authentication still comes
   before the body, so an unauthenticated caller gets `not-authenticated` whatever it sends. A caller with no submit
   grant that sends a bad body, a forged `role` field among them, now gets `invalid-request` where it got
   `forbidden`. That widens nothing: no run is admitted and no run field is read either way, and the answer names
   only what is wrong with the body.
6. Discovery cost. One Authorizer call per catalog entry. `Ports` caps the catalog at `max-workflows`, 100, so one
   discovery request makes at most 100 calls. There was no cap before.
7. Version. The resource carries the version; the reference adapter grants by id, all versions. A production adapter
   can decide per version. The conformance rows differ by workflow id only, so an adapter that grants per id passes.
8. Revision scheme v2. The scheme keyword is hashed into each reference revision and stored nowhere. What stores a
   revision: each run's `:run/policy-revision`, the revision that admitted it, kept in its admission and its history
   hash chain; and, once the controls PR lands, approvals and acceptances, which bind to a revision. After an upgrade
   every reference revision changes. A stored run keeps the revision that admitted it and reads as before. An
   approval or acceptance bound to a revision from before the upgrade no longer matches the current one, so it is
   stale and refused, as any revision change makes it. Adapters other than the reference adapter name their own
   revisions and are unaffected.
9. Import graph within `job-service` is unchanged: `service -> access`, `access -> caller-identity`, all downward.

## Testing Plan

1. `caller-identity`:
   1. `port_test`: a resource without a workflow, with a blank workflow id, or with an extra workflow key is
      `invalid-input`.
   2. `directory_test`: a member without `:member/workflows`, and one with a blank workflow id, are refused.
   3. `reference_test`: bob's deploy submit is `:denied/workflow-not-granted`; the reference adapter conforms; and
      the same adapter over grants that cover every workflow fails exactly the two workflow denials and the workflow
      edit.
   4. `conformance_test`: 32 checks; an adapter that allows everything passes alice's deploy submit, and one whose
      revision follows each tenant's part of the scenario passes the workflow edit.
2. `job-service`:
   1. Discovery: alice sees implement and deploy, bob implement, carol nothing. bob's deploy submit is `forbidden`
      with `:denied/workflow-not-granted`.
   2. An Authorizer that records what it is asked: discovery asks per catalog entry, a submit and its replay ask
      about the submitted workflow, and a read about the stored run's, version 2.0.0 included.
   3. Reads: bob's denied read of alice's run equals a read of the same id on an empty store, as whole values; so
      does carol's read of alice's deploy run. Another tenant's run is `not-found` under an Authorizer that allows
      everything.
   4. Faults: an Authorizer that throws is `adapter-failed` from discovery and from a read.
   5. Submit refusals: an unauthenticated caller with a forged body gets `not-authenticated`; carol's forged `role`
      gets `invalid-request`; a release workflow, unpublished, gets `unknown-workflow`.
   6. Ports: a catalog of 101 is `invalid-ports`; one of 100 is taken.
   7. `events_test`: `events` and `inspect` still answer the same anomaly for each refused request, now `not-found`
      for bob.
3. Counts: `caller-identity` 14 tests, 81 assertions; `job-service` 16 tests, 63 assertions; 0 failures
   (`poly test project:js brick:caller-identity:job-service`). poly check OK; the opt-in profile test 2 tests,
   7 assertions; clj-kondo and stratum-lint clean.
4. Mutants: 27 of 27 caught, one per guard, by the same script as #2821: apply each mutant, run the four
   `caller-identity` and three `job-service` test namespaces through the shared JVM lock, and restore the file
   byte-identically (checked by SHA-256). All 27 ran on e94cc2c69 after a passing baseline of 30 tests and 144
   assertions. The commit after it adds only REPL comment blocks.

   | # | Mutant | File | Result |
   |---|---|---|---|
   | 1 | Resource: the workflow may be left out | `ai/miniforge/caller_identity/schema.clj` | caught |
   | 2 | WorkflowRef: a blank workflow id is accepted | `ai/miniforge/caller_identity/schema.clj` | caught |
   | 3 | WorkflowRef: other keys are accepted | `ai/miniforge/caller_identity/schema.clj` | caught |
   | 4 | Directory: a member may leave out its workflows | `ai/miniforge/caller_identity/reference/directory.clj` | caught |
   | 5 | Directory: a blank workflow id is accepted | `ai/miniforge/caller_identity/reference/directory.clj` | caught |
   | 6 | decision: no workflow check | `ai/miniforge/caller_identity/reference/adapter.clj` | caught |
   | 7 | decision: the check reads the version, not the id | `ai/miniforge/caller_identity/reference/adapter.clj` | caught |
   | 8 | tenant-slice: workflows left out of the revision | `ai/miniforge/caller_identity/reference/revision.clj` | caught |
   | 9 | check-authorization: the workflow rows are not checked | `ai/miniforge/caller_identity/conformance.clj` | caught |
   | 10 | check-authorization: the workflow rows are decided on implement | `ai/miniforge/caller_identity/conformance.clj` | caught |
   | 11 | edits: no workflow-grant edit | `ai/miniforge/caller_identity/conformance.clj` | caught |
   | 12 | scenario: alice's grants cover implement alone | `ai/miniforge/caller_identity/conformance_scenario.clj` | caught |
   | 13 | run: the workflow id is ignored | `ai/miniforge/caller_identity/conformance_scenario.clj` | caught |
   | 14 | own-run: no workflow | `ai/miniforge/job_service/access.clj` | caught |
   | 15 | run-in: every run is an implement run | `ai/miniforge/job_service/access.clj` | caught |
   | 16 | workflow-ref: the version is not passed | `ai/miniforge/job_service/access.clj` | caught |
   | 17 | receipt: the replay read names the catalog's first workflow | `ai/miniforge/job_service/service.clj` | caught |
   | 18 | usable: a denied workflow is listed | `ai/miniforge/job_service/service.clj` | caught |
   | 19 | usable: an Authorizer fault is skipped | `ai/miniforge/job_service/service.clj` | caught |
   | 20 | submit!: the decision names the catalog's first workflow | `ai/miniforge/job_service/service.clj` | caught |
   | 21 | submit!: the body is read before authentication | `ai/miniforge/job_service/service.clj` | caught |
   | 22 | visible: a denied read is forbidden | `ai/miniforge/job_service/service.clj` | caught |
   | 23 | visible: an Authorizer fault on a read is not-found | `ai/miniforge/job_service/service.clj` | caught |
   | 24 | visible: another tenant's run goes to the Authorizer | `ai/miniforge/job_service/service.clj` | caught |
   | 25 | visible: no read check | `ai/miniforge/job_service/service.clj` | caught |
   | 26 | Ports: no cap on the catalog | `ai/miniforge/job_service/interface.clj` | caught |
   | 27 | Ports: the cap is one lower | `ai/miniforge/job_service/interface.clj` | caught |

## Size

`bb pr-budget` against `feat/job-service-events` counts 432 reportable lines, under the 600 ceiling. The commits
count 134, 109, 171 and 26; the doc commit counts 0. Each commit passes both bricks' tests on its own.

## Deployment Plan

Nothing deploys. The components are reached only through the opt-in `job-service` project. A local directory file
for the reference adapter needs `:member/workflows` on each member; one without it is refused at load.

## Follow-ups

1. Controls PR: control, approve and accept check `readable` first, so a caller that may not read the run gets
   `not-found`; then they decide the action on the same resource, and a denial is `forbidden`.
2. HTTP PR doc: each events page re-hashes the history from the start, and the store's `run-history` already reads
   and verifies the whole chain, so reading a long history page by page costs O(n²/page). Revisit when histories get
   long.

## Rules Review Notes

1. Anomalies stay data at both interfaces (005); the port refuses a resource without a workflow as `invalid-input`.
2. No new catch; the Authorizer is still called through the port, which wraps adapter throws.
3. Each changed namespace keeps its strata, at most three (210). The seven `caller-identity` namespaces this PR
   changes had no REPL `(comment …)` block; each now ends with one, and every form in them evaluates.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Builds on #2821 (merged) and #2822, the events operation.

## Checklist

- [x] Workflow in the resource, reference grants, conformance rows, job-service scoping, tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
