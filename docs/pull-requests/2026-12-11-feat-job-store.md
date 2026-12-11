<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-store): the JobStore port, an in-memory adapter and its conformance checks

## Overview

This PR adds the `job-store` component: where the hosted job service (#2508) keeps each run and the events
that moved it. It defines the `JobStore` port, an in-memory adapter for tests, and conformance checks that
every adapter must pass. The adapter on a `LedgerStore`, durable on a file or journal ledger, follows in a
stacked PR.

## Motivation

The plan for #2508 puts the store between the run state and the service: contract, run state, the two
ports, store, service. The service PR calls this port. Splitting the store into the port with its
reference adapter here, and the durable adapter next, keeps each PR under the 600-line budget; the whole
store measured 697 reportable lines.

## Layer

Domain port. One new opt-in component, `job-store`, added to the `job-service` project. Base branch:
`refactor/ledger-store` (#2804), at its merge with main, to keep the store PRs in one line. This PR does not
use `ledger-store`; its base moves to `main` when #2804 merges.

## Changes in Detail

1. `interface.protocol`: the `JobStore` protocol. `create-run!`, `read-run`, `list-runs`, `append-event!`,
   `run-history` and `uncommitted-events`, and the four guarantees every adapter keeps:
   1. A submission is admitted once per scope and idempotency key. A replay with the same request digest
      returns the stored run; another digest is an `idempotency-conflict`.
   2. A run changes only by an event written against the revision the writer read. Of writers naming one
      revision, exactly one succeeds; the others get `stale-revision`.
   3. The stored events replay from the admission through `job-run/transition` to the stored run, history
      hash included.
   4. A run is listed under its scope and each outer part of it. The store does no authorization.
2. `limits` and `config/job-store/limits.edn`: the scope's maximum depth and element length and the
   idempotency key's maximum length, checked against a schema when the file loads. The `:scope` and
   `:submission` schemas are built from them.
3. `history`: the rules adapters share. The claim's digest check, the revision check, the prefixes a scope
   is listed under, and `verified`, which replays a stored history and refuses one that does not reproduce
   the stored run (`history-broken`).
4. `memory`: the in-memory adapter. One atom; each operation is one compare-and-set of the whole state, so
   no write is half done.
5. `interface`: each operation checks the store and its inputs before an adapter sees them and refuses the
   wrong shape as `:invalid-input`. `check-adapter` runs the conformance checks.
6. `conformance` and `conformance-scenario`: the checks as data, as caller-identity's are, so an adapter
   outside this repo runs them from its own tests.
7. `refusal` and the message catalog: `invalid-input`, `invalid-limits`, `idempotency-conflict`,
   `run-id-taken`, `run-not-found`, `stale-revision`, `history-broken` and `store-unavailable` (used by the
   ledger adapter next).
8. Wiring: `deps.edn` paths, the `job-service` project and its `:necessary` list, and the opt-in brick list
   in `development/test/opt_in_profile_test.clj`.

## Design Notes

1. **Scope.** A submission's scope is a vector, outermost first, such as `["tenant-a" "alice"]`. A run is
   listed under every prefix, so `list-runs ["tenant-a"]` returns the tenant's runs and
   `["tenant-a" "alice"]` one caller's. The idempotency key is scoped to the whole vector. `read-run` returns
   the scope with the run, because the closed `Run` schema holds neither tenant nor owner, and the service
   needs both to ask the Authorizer about a run it reads by id.
2. **Scope elements.** Each element is visible ASCII (`\x21` to `\x7E`), at least one character and at most
   `:scope/max-element-chars`; the vector has at most `:scope/max-depth` elements. So no element is empty,
   blank, spaced or out of range. Index keys are vectors, never joined strings, so an element holding `/`
   names its own scope: the conformance checks list `["tenant-a/alice"]` apart from `["tenant-a" "alice"]`
   and from `["tenant-a"]`.
3. **Authorization stays out of the store.** The store answers for whatever scope or run it is named. A
   service that lists `["tenant-a"]` must first have the Authorizer approve tenant-wide listing for the
   caller; one that reads a run by id must authorize against the scope `read-run` returns before it releases
   the run. The store checks neither.
4. **Updates are events, not run values.** `append-event!` takes the revision the caller read and an event,
   and the store applies `job-run/transition` itself. A caller cannot store a run value its events do not
   produce, so the history replays to the run by construction, and `stale-revision` covers both a stale
   read and a lost race.
5. **History is checked when read.** `run-history` replays the stored events and returns them only when they
   reproduce the stored run, history hash included; otherwise `history-broken`, a `:fault`.
6. **`uncommitted-events`** reports events written for a run but on no path back from its history hash. The
   memory adapter writes atomically and always reports none; the ledger adapter uses it for an append cut off
   between its event and its run.
7. **A run id another scope holds.** A create whose run id is another submission's run is `run-id-taken`,
   and it leaves nothing a retry with the same scope and key would follow to that run. Retrying with the
   same id is refused the same way; retrying with a fresh id is admitted. No refusal carries the other
   run's data. Run ids are random UUIDs from the service, but a caller bug can repeat one, so the check
   `:create/retry-after-a-taken-run-id` holds every adapter to the same answer.
8. **Limits are config** (rule 007), validated when `limits.edn` loads. Limits off their schema make every
   interface call return the `invalid-limits` fault, as job-run's model does for a bad model.
9. The ledger adapter's design (claim key, run compare-and-set as the commit point, events keyed by history
   hash, the per-scope index and what a crash leaves) is in the next PR's design notes.

## Testing Plan

1. `conformance_test`:
   1. The memory adapter passes all 17 checks:
      1. Create: admit, replay with the same digest, replay with another digest, a replay after that refusal
         still returning the run, the same key in another scope, a run id another submission holds, retries
         after that refusal in a third scope (the same id refused again, a fresh id admitted, and only the
         fresh run listed), and three creates at once, two of them one key.
      2. Read: the run with its scope, and an unknown run refused by read, history, uncommitted events and
         append.
      3. Update: appends in order, a stale revision, a model refusal that changes nothing, and two writers
         on one revision with exactly one success.
      4. History: the stored events replay to the stored history hash; refusals leave nothing uncommitted.
      5. List: by tenant, by caller, an element holding `/`, another tenant, and an unknown scope.
   2. A test adapter that loses history, knows every run id, and lists a caller's runs as its tenant's fails
      exactly the three checks that cover those.
2. `interface_test`: inputs of the wrong shape are `:invalid-input`. Scope elements that are empty, blank,
   spaced, control, non-ASCII or a lone surrogate are refused, as are lists, keywords and UUIDs. A scope at
   the configured depth and element length is accepted and one past either is refused, with the bounds read
   from the config, not literals. Limits off their schema are the `invalid-limits` fault.
3. `memory_test`: a stored history that no longer replays to its run is `history-broken`.
4. Counts: 5 tests, 38 assertions, 0 failures (`poly test project:js brick:job-store`); poly check OK; the
   opt-in profile test 2 tests, 7 assertions.
5. Mutants: 18 of 18 caught. A script applied each mutant, ran the three job-store test namespaces, and
   restored the file byte-identically, checked by SHA-256. The baseline run passed (5 tests, 38
   assertions). Seventeen mutants failed an assertion; mutant 14 raised an error in `invalid-input-test`,
   where a keyword reaches the adapter as a store. None failed by a compile error. The run was made before
   this branch moved onto #2804's merge with main and before the `conflict-changes-nothing` and
   `retry-after-a-taken-run-id` checks were added; the four files it mutates are byte-identical at this PR's
   head.

| # | Mutant | File | Result |
|---|---|---|---|
| 1 | a replay with another digest is accepted | `ai/miniforge/job_store/history.clj` | caught |
| 2 | a stale revision is accepted | `ai/miniforge/job_store/history.clj` | caught |
| 3 | a history that does not replay is accepted | `ai/miniforge/job_store/history.clj` | caught |
| 4 | a run is listed under its full scope only | `ai/miniforge/job_store/history.clj` | caught |
| 5 | memory: a run id another submission holds is taken over | `ai/miniforge/job_store/memory.clj` | caught |
| 6 | memory: a replay admits again | `ai/miniforge/job_store/memory.clj` | caught |
| 7 | memory: claims are ignored | `ai/miniforge/job_store/memory.clj` | caught |
| 8 | memory: an append to an unknown run is not refused as not found | `ai/miniforge/job_store/memory.clj` | caught |
| 9 | memory: a lost compare-and-set overwrites | `ai/miniforge/job_store/memory.clj` | caught |
| 10 | memory: reading an unknown run is not refused | `ai/miniforge/job_store/memory.clj` | caught |
| 11 | memory: history of an unknown run is not refused | `ai/miniforge/job_store/memory.clj` | caught |
| 12 | memory: uncommitted events of an unknown run are not refused | `ai/miniforge/job_store/memory.clj` | caught |
| 13 | interface: inputs are not checked | `ai/miniforge/job_store/interface.clj` | caught |
| 14 | interface: a value that is not a store reaches the adapter | `ai/miniforge/job_store/interface.clj` | caught |
| 15 | limits: a config off its schema is accepted | `ai/miniforge/job_store/limits.clj` | caught |
| 16 | limits: a scope element may hold a space | `ai/miniforge/job_store/limits.clj` | caught |
| 17 | limits: an empty scope is accepted | `ai/miniforge/job_store/limits.clj` | caught |
| 18 | limits: scope depth is not bounded | `ai/miniforge/job_store/limits.clj` | caught |

1. Other checks: poly check, clj-kondo, stratum-lint and the stratum autofix dry run are clean; the
   opt-in profile test passes with `job-store` in the opt-in brick list.

## Size

`bb pr-budget` counts 544 reportable lines against the 600 ceiling, measured from `refactor/ledger-store`
(#2804). The whole store measured 697, so the ledger adapter follows in its own PR.

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Base: #2804, `refactor/ledger-store`.
3. Next: the ledger adapter, `feat/job-store-ledger`, stacked on this PR.

## Checklist

- [x] Port, in-memory adapter and conformance checks, with tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
