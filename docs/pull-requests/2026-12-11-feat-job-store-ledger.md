<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-store): keep runs and their histories on a LedgerStore

## Overview

This PR adds the job store's durable adapter: `ledger-backed-store` keeps runs, their event histories and
the per-scope run lists on any `LedgerStore`, durable on a file or journal ledger. It passes the
conformance checks of the previous PR, plus new checks for what only a durable adapter meets: an append
cut off between its event and its run, a create cut off at each of its writes, a ledger whose every write
loses a race, and a reopen.

## Motivation

The hosted job service (#2508) must keep run state across restarts, and its plan names the existing
`LedgerStore` for that. #2804 moved the port and its stores into `ledger-store`, so the job store depends on
the stores alone, not on the environment controller.

## Layer

Infrastructure adapter. Changes inside `job-store`; the `job-service` project gains `ledger-store` and the
bricks it needs (`file-durability`, `resource-cleanup`). Base branch: `main`, after #2808 merged as 2091b3331.

## Changes in Detail

1. `ledger.entries`: the adapter's keys, and its reads and compare-and-set writes. `held` writes an entry only where
   none is and returns whichever entry won; `claimed!` does the same for a claim, and replaces a claim whose run
   another claim holds (design note 3); `listed!` adds a run id to a scope's list only when absent; `stored-run`
   reads a run with its ledger revision; `chain` reads a run's events back along their previous hashes and checks
   each link (design note 5). `held`, `claimed!` and `listed!` each retry a lost compare-and-set at most `max-tries`
   (64) times (design note 7).
2. `ledger`: `LedgerJobStore`, the `JobStore` operations on those entries. A listing returns its runs in
   `history/oldest-first` order (design note 2); `uncommitted-events` lists the ledger's keys before it
   reads the run (design note 4).
3. `interface/ledger-backed-store`: a job store on a ledger store, refusing anything that is not one.
4. `conformance-faults`: the checks a harness runs when it can cause each fault (`:crash!`,
   `:cut-off-at`, `:contended`, `:reopen`). `check-adapter` now runs these after the core checks.
5. `history/within?`, for the listing's scope filter, and `history/admitted-hash`, the history hash a run's
   admission gives. `conformance/appended` and `listed-ids` become public
   for the fault checks.
6. Wiring: `job-store` depends on `ledger-store`; the `job-service` project and its `:necessary` list gain
   `ledger-store`, `file-durability` and `resource-cleanup`.

## Design Notes

A `LedgerStore` write covers one key, so a create or an append is several writes. The design decides
which write commits each, and what a reader sees when a process stops between them.

1. **Keys.** One fact per key, all vectors: the claim `[:job-store/claim key & scope]`, each scope prefix's
   run ids `[:job-store/scope & prefix]`, the run `[:job-store/run id]`, and each event
   `[:job-store/event id history-hash]`. The file and journal ledgers name a key by its content hash, so no
   scope element can join another or name another scope's prefix.
2. **Create: claim, then lists, then the run.**
   1. The claim is written where none is, by compare-and-set, so one submission holds each scope and key;
      a replay reads it, and another digest is an `idempotency-conflict`.
   2. The run id is added to the list of each prefix of the scope, outermost first, each only when absent.
   3. The run is written where none is. Its entry names its claim key and request digest. A create returns
      the run only when both match its own; otherwise it is `run-id-taken`, so a create never returns
      another submission's run.
   4. A listing reads each listed id's run and leaves out an id with no run yet, and one whose run has a
      scope outside the one listed (an id added before `run-id-taken` was found). It returns the runs oldest
      first by `:run/created-at`, ties by run id, as the protocol states (#2808). The order cannot come from
      the lists: each takes ids in the order its writes land. A create that lists its run under the tenant,
      then pauses while another create runs whole, leaves the tenant list as `[A B]` and the caller list as
      `[B A]`; a create refused after its tenant list write and retried later does the same. Ties use
      `java.util.UUID/compareTo`, which compares signed longs, so a future paging cursor must be compared by
      the store, not by clients as strings.
   5. So a create cut off at any write leaves nothing a listing shows, and a run that exists is in every
      list of its scope, because the lists are written before it. No list holds an id twice, since an id is
      added only when absent and two writers of one list cannot both succeed. Replaying the submission
      finishes the create. The index is not derived at read time; the conformance check
      `:crash/create-cut-off-at-each-write` covers each window: it cuts a create off at its first, second,
      third and fourth write in turn, and checks that the cut-off run is neither read nor listed, that two retries of
      the submission under the same key give `created?` true then false, and that each list then holds the created run
      alone, which reads back.
3. **A claim whose run another claim holds.** A create refused as `run-id-taken` has already written its
   claim, which names the taken id. So before a create goes on with a claim it finds, it reads the run that
   claim names.
   1. When that run's entry names another claim, the claim found can never lead to its own run, because a
      run entry never changes its claim. The create replaces it with its own submission, by compare-and-set
      at the revision it read. Of two such retries, one replaces it and the other reads the new claim.
   2. A retry with a fresh run id is therefore admitted, as on the memory adapter, which writes nothing for
      a refused create. The core check `:create/retry-after-a-taken-run-id` (#2808) runs on both adapters:
      two scopes, a forced run-id collision, then retries with the first scope's key.
   3. Checking the run id before writing the claim was the alternative. It still leaves a window: another
      scope can take the id between the check and the run's write. Replacing a dead claim covers that case.
   4. Only create follows a claim. Read, history and append go by run id. A listing goes by a scope's list
      and keeps only runs whose stored scope is within the one asked for, so the taken id, left in the
      retrying scope's lists, is never shown there. No path returns another scope's run.
4. **Append: the event, then the run.**
   1. The event record `{previous-hash event}` is written under the history hash the run will have after
      the event, where none is.
   2. The run is written by compare-and-set against the ledger revision it was read at. This write is the
      commit point: of two writers on one revision, one wins and the other gets `stale-revision`.
   3. A crash between the two leaves the run as it was, and its history still replays. The event is on no
      path back from the run's history hash, so a reader detects it: `uncommitted-events` lists it. It lists
      the ledger's keys before it reads the run. An event in that listing that commits before the run is read
      is on the chain of the run it reads, so a committed event is never reported. Read in the other order,
      two appends that commit between the reads would both be reported although both are committed.
   4. A loser's or a crashed writer's event does not block the winner. A different event at the same
      revision leads to a different history hash and so a different key. The same event at the same
      revision has the same key and the same record, which `held` accepts, so a retry commits.
   5. Events keyed by revision would not have these properties: an orphan at revision n+1 would hold the
      key the winner needs, and `LedgerStore` has no delete.
5. **History.** `chain` reads exactly `:run/revision` records back from the run's history hash. Each record's
   key must be `job-run/next-history-hash` of its previous hash and event, the step `transition` chains, and the
   walk must end at the admission's history hash. `run-history` then replays the events through
   `job-run/transition` and requires the stored run, history hash included. A missing record is `history-broken`
   with `:job-store/missing-event`. A changed event, a changed or redirected previous hash, or a run whose
   admission no longer gives its chain's start is `:job-store/link-mismatch`. A run changed outside its hashes
   is `:job-store/replay-mismatch`. A stored revision that is not a natural number is
   `:job-store/malformed-revision`, refused before the walk starts. An admission that no longer admits gives no
   hash to end at, so a run that also lost its history hash is `link-mismatch` too. `uncommitted-events` reads
   through the same `chain`, so it refuses a broken chain instead of reporting a committed record as uncommitted.
6. **Authorization stays out of the store.** It answers for whatever scope or run it is named. A service
   that lists `["tenant-a"]` must first have the Authorizer approve tenant-wide listing; one that reads a run
   by id authorizes against the scope `read-run` returns before releasing the run.
7. **Ledger refusals.** A lost compare-and-set is retried where it happens, at most `max-tries` (64) times
   for one write. Past that the write gives up as `store-unavailable`, naming the key's kind
   (`:job-store/claim`, `:job-store/scope`, `:job-store/run` or `:job-store/event`) and the tries, not the
   values in the key. So a ledger that keeps answering conflict cannot hold a request forever. A lost race
   means another writer succeeded, so a working store retries a few times at most; the bound is a named
   constant in `ledger.entries`, not config, because it guards a fault, not a tuning choice. Any other
   ledger refusal is `store-unavailable`, with the ledger's anomaly kept under `:job-store/ledger-anomaly`.
8. **Known limits.**
   1. Each scope list is one entry, rewritten on every create in that scope; a journal ledger keeps every
      revision of it. Enough for the pilot; a later PR can split lists if a tenant's runs grow large.
   2. `uncommitted-events` reads every entry in the ledger. It is a recovery path, not a request path.
   3. An event key that already holds a different record (only by tampering, or a SHA-256 collision) is
      accepted by the append; `run-history` then refuses the run.
   4. The ledger is the job store's own: `agent-environment`'s `all-entries` reads every entry as a lease,
      so the job store needs its own directory.

## Testing Plan

1. `conformance_test`: the memory adapter passes the 20 core checks; the ledger adapter on a memory, a file
   and a journal ledger passes them plus the five fault checks, and on the file and journal ledgers the
   reopen check. The create cut-off check cuts each of a create's four writes: the claim, two scope lists,
   the run. The contention check, `:contention/create-gives-up`, runs a create on a ledger whose every write
   loses a race and requires `store-unavailable` within 10 seconds.
2. `ledger_test`:
   1. Broken histories are `history-broken`. A run whose history hash leads to a missing event is
      `missing-event`. An event changed after commit is `link-mismatch`, and so are a revision-1 record whose
      previous hash alone was changed, a previous hash redirected to a copy of its record under another key, and a
      run whose admission no longer gives its chain's start; for these three both `run-history` and
      `uncommitted-events` refuse. So is a revision-0 run that lost both its admission time and its history
      hash. A stored revision that is missing or a string is `malformed-revision` from both reads. A run changed
      outside its hashes is `replay-mismatch`.
   2. A ledger that refuses everything makes every operation `store-unavailable`.
   3. `ledger-backed-store` refuses a value that is not a ledger store.
   4. A run entry naming this claim but another request digest is never returned: a replay is
      `run-id-taken`.
   5. Races forced in a fixed order by a ledger that runs another writer first: a create that loses its claim
      and its list goes on with the winners'; an append whose run write fails changes nothing and leaves its
      event uncommitted; an append that loses the run to another writer's cancel is `stale-revision`, and
      its event stays uncommitted.
   6. A ledger whose writes of one key kind always lose a race, for each kind in turn: the claim, the scope
      list and the run on create, and the event on append. Each gives up as `store-unavailable` naming only
      that kind and the 64 tries, under a 10-second timeout, so a missing bound fails the test rather than
      hanging it.
   7. A ledger whose first key listing first commits two appends: `uncommitted-events` reports neither, and
      the run is at revision 2.
   8. Interleaved creates in one caller scope, created-at in submission order: run 1 lists itself under the
      tenant, run 2 is created whole, then run 1 lists itself under the caller. Then a second store where run
      1's create is refused at its caller list write, run 2 is created, and run 1's create is retried. In both,
      the tenant's and the caller's listings return `[run-1 run-2]`.
3. `property_test`: 24 seeded random walks of valid transitions, alternating file and journal ledgers. Each
   walk appended to the store and read back after a reopen equals the walk done in memory: the run, the
   events, and no uncommitted events.
4. Counts: 17 tests, 392 assertions, 0 failures for `job-store` (`poly test project:js brick:job-store:job-run`, on
   2c96b68da); `job-run` 17 tests, 227 assertions; poly check OK. The ledger adapter passes the race check as #2808
   now states it (revision 1, only the winner's event, the winner's run stored) on all three ledgers.
5. Mutants: 42 of 42 caught. A script applied each mutant, ran the five job-store test namespaces, and restored the
   file byte-identically, checked by SHA-256. Mutants 1 to 32 ran on 7bf9c8d37, with a passing baseline (14 tests,
   369 assertions). Mutants 33 to 38 cover the review fixes since (the retry bound, the recovery order and the
   listing order) and ran on 80bb79afa, with a passing baseline (17 tests, 385 assertions). Thirty-one of the first
   32 failed an assertion; mutant 14 raised an error in `ledger-adapter-conforms-test`, where an unknown run read as
   `{}` reaches code that needs a run. All six of the rest failed an assertion. Mutants 33 to 35 each remove one
   loop's bound: that loop then spins until the 10-second timeout in `endless-conflict-test`, which fails, and the
   runner's exit ends the spinning thread. Mutant 34 also fails the contention check, whose create loses its claim
   write first. Mutant 37 fails `appends-during-recovery-test`; mutant 38 fails `interleaved-creates-test` and the
   conformance order check. Mutants 39 and 40, from the history link thread, ran on 720b2de88 with a passing
   baseline (17 tests, 389 assertions); both failed an assertion in `broken-history-test`. Mutant 39 fails the
   changed-event and redirected-previous cases; mutant 40 fails the case whose admission no longer gives its chain's
   start. Mutants 41 and 42, from the malformed-revision thread, ran on 2c96b68da with a passing baseline (17 tests,
   392 assertions), with 39 and 40 again on the reshaped `chain`, all four caught. Mutant 41 drops the revision
   check: both malformed-revision cases raise the original error from `pos?`. Mutant 42 lets a missing admitted
   hash match a missing history hash and fails the revision-0 case. On that run mutant 40 also fails it.

| # | Mutant | File | Result |
|---|---|---|---|
| 1 | a lost race is never seen as one | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 2 | ledger refusals pass through as they are | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 3 | a lost race is reported as unavailable | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 4 | every read looks empty to a first writer | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 5 | a scope list takes an id it already holds | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 6 | a claim whose run another claim holds is never replaced | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 7 | every claim is replaced | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 8 | held does not retry a lost race | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 9 | held ignores a failed write | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 10 | held returns its own entry, not the one it found | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 11 | claimed! does not retry a lost race | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 12 | claimed! ignores a failed write | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 13 | listed! does not retry a lost race | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 14 | an unknown run reads as empty | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 15 | a missing event ends the chain early | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 16 | the chain stops one event short | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 17 | a failed list write is ignored | `ai/miniforge/job_store/ledger.clj` | caught |
| 18 | a create returns whatever run the id holds | `ai/miniforge/job_store/ledger.clj` | caught |
| 19 | a create ignores the run's request digest | `ai/miniforge/job_store/ledger.clj` | caught |
| 20 | every create reports created | `ai/miniforge/job_store/ledger.clj` | caught |
| 21 | a lost race on the run is reported as applied | `ai/miniforge/job_store/ledger.clj` | caught |
| 22 | a failed run write is reported as applied | `ai/miniforge/job_store/ledger.clj` | caught |
| 23 | a listed id with no run fails the listing | `ai/miniforge/job_store/ledger.clj` | caught |
| 24 | a listing ignores the run's stored scope | `ai/miniforge/job_store/ledger.clj` | caught |
| 25 | committed events are reported uncommitted | `ai/miniforge/job_store/ledger.clj` | caught |
| 26 | other runs' events are reported uncommitted | `ai/miniforge/job_store/ledger.clj` | caught |
| 27 | a create skips the digest check | `ai/miniforge/job_store/ledger.clj` | caught |
| 28 | a create admits the caller's run id, not the claim's | `ai/miniforge/job_store/ledger.clj` | caught |
| 29 | an append skips the revision check | `ai/miniforge/job_store/ledger.clj` | caught |
| 30 | an append writes the run before its event | `ai/miniforge/job_store/ledger.clj` | caught |
| 31 | the ledger constructor takes any value | `ai/miniforge/job_store/interface.clj` | caught |
| 32 | every scope is within every prefix | `ai/miniforge/job_store/history.clj` | caught |
| 33 | held: no bound on lost races | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 34 | claimed!: no bound on lost races | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 35 | listed!: no bound on lost races | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 36 | contended: names the whole key, not its kind | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 37 | uncommitted: reads the run before listing the keys | `ai/miniforge/job_store/ledger.clj` | caught |
| 38 | listed-runs: returns the scope list's order | `ai/miniforge/job_store/ledger.clj` | caught |
| 39 | chain: a record's key is not checked | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 40 | chain: the walk's end is not checked | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 41 | chain: a stored revision is not checked before the walk | `ai/miniforge/job_store/ledger/entries.clj` | caught |
| 42 | chain: no admitted hash matches no history hash | `ai/miniforge/job_store/ledger/entries.clj` | caught |

1. Other checks: poly check OK; clj-kondo, stratum-lint and the stratum autofix are clean on every changed
   file; the pre-commit hook passed on every commit.

## Size

`bb pr-budget` counts 723 reportable lines, over the 600 ceiling, measured from its merge base with
`main`. It was 542 when the PR opened. Review found five faults in the adapter's own
guarantees, and their fixes and tests added 181 lines:

1. A write that kept losing its compare-and-set retried forever inside a request.
2. `uncommitted-events` could report committed events as uncommitted while appends ran.
3. Listings of two scopes could return the same runs in different orders.
4. The history chain trusted each record's previous hash.
5. A stored run with a malformed revision made the history reads throw.

They fix this adapter's own guarantees, so they stay with it rather than in a later PR.

MINIFORGE_PR_BUDGET_OVERRIDE: 723 reportable lines. The lines over 600 are fixes from review to the ledger adapter's
own guarantees (the bound on lost-race retries, the recovery read order, the listing order, the history link checks
and the malformed-revision check), with their tests.

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. #2804 (merged): `ledger-store`, the port and stores this adapter runs on.
3. #2808 (merged as 2091b3331): the port, the memory adapter and the core checks.
4. Next: the service, which calls this store and the Authorizer.

## Checklist

- [x] Ledger adapter, fault checks and property test
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
