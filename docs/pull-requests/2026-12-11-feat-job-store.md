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

Domain port. One new opt-in component, `job-store`, added to the `job-service` project. Base branch: `main`. It was
stacked on #2804, the `ledger-store` extraction, until that merged; this PR does not use `ledger-store`. Outside the
new component, job-run's interface
exports its `Admission` and `Event` schemas, and a job-contract test names its locale.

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

   A replay returns the stored run as it is now, not the run as admitted. `list-runs` returns runs oldest first by
   `:run/created-at`, ties by run id.
2. `limits` and `config/job-store/limits.edn`: the scope's maximum depth and element length and the
   idempotency key's maximum length, checked against a schema when the file loads. The `:scope` and `:submission`
   schemas are built from them; a submission's admission must be a `job-run/Admission`. The element pattern joins its
   bound with `str`, not `format`,
   whose digits follow the default locale. `Limits` sets outer bounds: a scope at most 16 deep, an element or a key at
   most 1024 characters. `read-limits` returns the `unreadable-limits` fault for a missing resource or text that is not
   EDN, instead of throwing.
3. `history`: the rules adapters share. The claim's digest check, the revision check, the prefixes a scope
   is listed under, `oldest-first`, the order every listing returns, and `verified`, which replays a stored history and
   refuses one that does not reproduce
   the stored run (`history-broken`).
4. `memory`: the in-memory adapter. One atom; each operation is one compare-and-set of the whole state, so
   no write is half done.
5. `interface`: each operation checks the store and its inputs before an adapter sees them and refuses the
   wrong shape as `:invalid-input`. `append-event!` checks the event against `job-run/Event`, so a malformed
   event is refused the same way whatever the run's state. `check-adapter` runs the conformance checks.
6. `conformance` and `conformance-scenario`: the checks as data, as caller-identity's are, so an adapter
   outside this repo runs them from its own tests.
7. `refusal` and the message catalog: `invalid-input`, `invalid-limits`, `unreadable-limits`, `idempotency-conflict`,
   `run-id-taken`, `run-not-found`, `stale-revision`, `history-broken` and `store-unavailable` (used by the
   ledger adapter next).
8. Wiring: `deps.edn` paths, the `job-service` project and its `:necessary` list, and the opt-in brick list
   in `development/test/opt_in_profile_test.clj`.
9. `job-run`: its interface exports `Admission` and `Event`, the Malli schemas `admit` and `transition` check, so the
  store checks admissions and events without a second copy of either shape. It also exports `next-history-hash`, the
  hash step `transition` chains, which the ledger adapter (#2814) uses to check each stored history link without a
  second copy of the step. `job-contract`'s digest test upper-cases UUIDs
   with `Locale/ROOT`.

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
8. **Limits are config** (rule 007), validated when `limits.edn` loads. Limits off their schema, or past the outer
  bounds (depth 16, 1024 characters), make every interface call return the `invalid-limits` fault, as job-run's model
  does for a bad model; a missing or unreadable file, the `unreadable-limits` fault. The outer bounds keep every pattern
  built from the limits valid, so loading the namespace never throws on a configured value.
9. **Listing order comes from the runs.** Every listing sorts by `[:run/created-at :run/id]`. The order in which a
   scope's index took each id does not count: in the ledger adapter two creates that interleave can leave the tenant
   index as `[A B]` and the caller index as `[B A]`. `:run/created-at` is the admission time the service stamps, which
   is what a caller means by oldest. The run id breaks ties, so the order is total and stable, and a later paged
   listing can use the pair as its cursor. This PR does not add paging.
10. The ledger adapter's design (claim key, run compare-and-set as the commit point, events keyed by history
    hash, the per-scope index and what a crash leaves) is in the next PR's design notes.

## Testing Plan

1. `conformance_test`:
   1. The memory adapter passes all 20 checks:
      1. Create: admit, replay with the same digest, replay with another digest, a replay after that refusal
         still returning the run, a replay after appends returning the current run (equal to what `read-run`
         returns), the same key in another scope, a run id another submission holds, retries after that refusal in
         a third scope (the same id refused again, a fresh id admitted, and only the fresh run listed), and three
         creates at once, two of them one key: one of the two admits, both get the same run, and every run a racer
         got back is what reading its id returns.
      2. Read: the run with its scope, and an unknown run refused by read, history, uncommitted events and
         append.
      3. Update: appends in order, a stale revision, a model refusal that changes nothing, and two writers on one
        revision with exactly one success, after which the run is at revision 1, its history holds only the winner's
        event, and the stored run is the one the winner got back.
      4. History: the stored events replay to the stored history hash; refusals leave nothing uncommitted.
      5. List: by tenant, by caller, an element holding `/`, another tenant, and an unknown scope. Three runs created
         newest first, alternating between two callers of one tenant, then two that share one `:run/created-at`,
         created in descending run-id order and split across the callers: the tenant's listing and each caller's
         return them oldest first, the tied two by run id. A run under `["tenant-g" "ivan" "proj-1"]` and one under
         its sibling `"proj-2"`: the tenant's and ivan's listings hold both, and `proj-1`'s only its own.
   2. A test adapter that loses history, knows every run id, and lists a caller's runs as its tenant's fails exactly the
     six checks that cover those: the history replay, the race (its history lacks the winner's event), unknown runs,
     scoped listing, the listing order (a caller's listing holds the other caller's run), and the deep scope (`proj-1`'s
     listing holds its sibling's run).
2. `interface_test`: inputs of the wrong shape are `:invalid-input`. Scope elements that are empty, blank,
   spaced, control, non-ASCII or a lone surrogate are refused, as are lists, keywords and UUIDs. A scope at
   the configured depth and element length is accepted and one past either is refused, with the bounds read
   from the config, not literals. Limits off their schema are the `invalid-limits` fault: limits at the outer bounds are
   taken, and one past any of them is refused. A missing source, or one that is not EDN, is the `unreadable-limits`
   fault, without a throw. A malformed event
   is `:invalid-input` on an unknown run and on a stale revision. With the default locale set to `ar-EG`,
   whose digits are not ASCII, `limits` reloads and bounds scopes as configured; against the old `format`
   call this test fails with `PatternSyntaxException`. A spy adapter that records every call shows that a malformed
   admission is `:invalid-input` and reaches no adapter, and that a valid one does.
3. `memory_test`: a stored history that no longer replays to its run is `history-broken`.
4. job-run's `transition_test`: the exported `Admission` and `Event` accept and refuse what `admit` and `transition` do,
   and `next-history-hash` gives the hash `transition` records for each event of a path.
5. Counts: 7 tests, 50 assertions, 0 failures for `job-store` (`poly test project:js
  brick:job-store:job-run:job-contract`); `job-run` 17 tests, 227 assertions; `job-contract` 29 tests,
   249 assertions; poly check OK; the opt-in profile test 2 tests, 7 assertions.
6. Mutants: 33 of 33 caught. A script applied each mutant, ran the three job-store test namespaces, and restored the
   file byte-identically, checked by SHA-256. They ran in seven groups, each on the code as it stood: mutants 1 to 20
   on 18efbcbc7, with a passing baseline (6 tests, 41 assertions); mutant 21, from the admission fix, on its own on
   b8647764e; mutants 22 to 27, from the overview fixes, on b0a2c9b69's tree, with a passing baseline (7 tests,
   50 assertions); mutants 28 and 29, from the second overview, on fb974a902; mutants 30 and 31, from the listing
   order, on 910640052; mutant 32, from the tie-break thread, on 5296d644d; and mutant 33, from the third overview, on
   85bb6d327. Thirty mutants failed an assertion. Three raised an error instead:
   1. Mutant 14, in `invalid-input-test`, where a keyword reaches the adapter as a store.
   2. Mutant 20, in `non-ascii-digit-locale-test`, where reloading `limits` under `ar-EG` throws
      `PatternSyntaxException`, the fault the test exists for.
   3. Mutant 25, in `scope-test`, where reading a missing or non-EDN source throws, the fault the test exists for.

   Mutants 26 and 27 change the memory adapter so a race is lost silently: one stores the loser's event after
   refusing it, the other reports an append without writing it. Both fail `:update/one-of-two-racing-writers`.
   Mutant 28 returns the admitted run on a replay and fails the replay checks, the new one after appends included.
   Mutant 29 returns a created run without storing it and fails most checks, `:create/at-once-admits-each-key-once`
   among them. Mutants 30, 31 and 32 fail `:list/oldest-first-in-every-scope`. Mutant 33 lists a run under its tenant
   and its whole scope only, and fails `:list/every-prefix-of-a-deep-scope`.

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
| 19 | interface: the event is not checked | `ai/miniforge/job_store/interface.clj` | caught |
| 20 | limits: the scope pattern is built with format | `ai/miniforge/job_store/limits.clj` | caught |
| 21 | limits: a submission's admission is any map | `ai/miniforge/job_store/limits.clj` | caught |
| 22 | limits: scope depth has no outer bound | `ai/miniforge/job_store/limits.clj` | caught |
| 23 | limits: element length has no outer bound | `ai/miniforge/job_store/limits.clj` | caught |
| 24 | limits: key length has no outer bound | `ai/miniforge/job_store/limits.clj` | caught |
| 25 | limits: an unreadable source throws | `ai/miniforge/job_store/limits.clj` | caught |
| 26 | memory: a stale append's event is stored after it is refused | `ai/miniforge/job_store/memory.clj` | caught |
| 27 | memory: an append reports success but writes nothing | `ai/miniforge/job_store/memory.clj` | caught |
| 28 | memory: a replay returns the submission's admitted run | `ai/miniforge/job_store/memory.clj` | caught |
| 29 | memory: a create returns its run without storing it | `ai/miniforge/job_store/memory.clj` | caught |
| 30 | memory: list-runs returns the scope list's order | `ai/miniforge/job_store/memory.clj` | caught |
| 31 | history: oldest-first sorts by run id alone | `ai/miniforge/job_store/history.clj` | caught |
| 32 | history: oldest-first sorts by created-at alone | `ai/miniforge/job_store/history.clj` | caught |
| 33 | memory: a run is listed under its tenant and whole scope only | `ai/miniforge/job_store/memory.clj` | caught |

1. Other checks: poly check, clj-kondo, stratum-lint and the stratum autofix dry run are clean; the
   opt-in profile test passes with `job-store` in the opt-in brick list.

## Size

`bb pr-budget` counts 723 reportable lines, over the 600 ceiling, measured from its merge base with `main`
after #2804 merged. It was 544 when the PR opened. Review found these faults in the port and its checks:

1. The scope pattern failed to load under a locale whose digits are not ASCII.
2. The interface did not check the event against job-run's shape.
3. The interface did not check the admission against job-run's shape.
4. An oversized or unreadable limits config threw while the namespace loaded.
5. The race check passed an adapter that stored the wrong outcome.
6. The replay and concurrent-create checks passed an adapter that returned a stale or unstored run.
7. `list-runs` promised an order that the ledger adapter's per-scope indexes cannot keep.
8. The ledger adapter trusted each stored event's previous hash, because job-run exported no hash step to check it with.
9. No check used a scope of more than two parts, so skipping the parts between went unseen.

Their fixes, tests and the three job-run exports added 179 lines. They guard the port's own inputs and
checks, so they stay with the port rather than in a later PR. The whole store measured 697, so the ledger
adapter follows in its own PR.

MINIFORGE_PR_BUDGET_OVERRIDE: 723 reportable lines. The lines over 600 are fixes from review to the port's contract
and boundary checks (the locale-safe scope pattern, the event and admission checks with job-run's Admission and Event
exports, job-run's next-history-hash export for the ledger adapter's link check, the limits' outer bounds and read
fault, the race, replay and concurrent-create checks' stored-state assertions, the listing order and the deep-scope
check) that belong with the port they define.

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Base: `main`. #2804, the `ledger-store` extraction, merged first.
3. Next: the ledger adapter, `feat/job-store-ledger`, stacked on this PR.

## Checklist

- [x] Port, in-memory adapter and conformance checks, with tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
