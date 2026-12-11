<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(ledger-store): move the LedgerStore port and its stores out of agent-environment

## Overview

This PR moves the `LedgerStore` port, its memory, file and journal stores, and ledger export and restore
from `agent-environment` into a new `ledger-store` component. Namespace names and requires change. One
thing changes in logic: export and restore take the placement check as a parameter instead of calling the
lease check themselves. `agent-environment.interface` keeps every function with the same name and arity
and passes its lease check, so its callers see no change. The protocol now lives only in `ledger-store`: the
old namespace, `agent-environment.interface.ledger`, is removed, and in-repo callers require `ledger-store`
directly.

## Motivation

The hosted job API (#2508) needs a durable store for runs, and its plan names "the existing LedgerStore".
The port lived inside `agent-environment`. A job store depending on it there would pull the environment
controller and its bricks (provider, tenancy, execution grants) into the job service. Moving the port and
the stores into their own component lets the job store depend on the stores alone. The job store PR is
stacked on this one.

## Layer

Infrastructure. One new opt-in component, `ledger-store`; callers in `agent-environment`, `audit-sink` and
the `agent-environments` project repointed. Base branch: `main`.

## Changes in Detail

### Moved with `git mv`

1. `agent_environment/interface/ledger.clj` to `ledger_store/interface/protocol.clj`: the protocol and
   `absent`.
2. `agent_environment/ledger/{memory,file,journal,disk,chain,chain_files,codec,printing,transfer,history_transfer}.clj`
   to `ledger_store/`, same file names.
3. Store tests `file_ledger_test`, `journal_ledger_test` and `history_transfer_test` to
   `components/ledger-store/test`, with the controller tests split out (see Testing Plan).

Git pairs the old `printing.clj` with `lease_digest.clj`, which keeps the longer docstrings, so
`ledger_store/printing.clj` shows as new rather than as a rename.

### The one logic change

`transfer/misplaced?` called `lease/current-lease`, `lease/request-key` and `lease/lease-key`, so the
stores could not move without the lease namespace. It is now `lease/misplaced?` in `agent-environment`,
unchanged. In `ledger-store`, `transfer/document`, `transfer/content-failure`, `transfer/export!`,
`transfer/restore!`, `history-transfer/misplaced-revision`, `history-transfer/replayed` and
`history-transfer/restore!` take the check as `misplaced?`. `agent-environment`'s `export-ledger!`,
`restore-ledger!` and `restore-ledger-history!` pass `lease/misplaced?`. History export never checked
placement and still does not.

### What stays in `agent-environment`

1. No compatibility namespace. `interface/ledger.clj` is deleted rather than kept as an alias: no code
   outside this repo depends on it, so the no-dead-code rule's default, deletion, applies. Every in-repo
   caller requires `ledger-store.interface.protocol` or `ledger-store.interface`. The store constructors
   (`memory-ledger`, `file-ledger`, `journal-ledger`, `ledger-history`) were always in
   `agent-environment.interface` and stay there, delegating to `ledger-store`.
2. `lease_digest.clj`, new: `plain-content-hash` and `stored-content-hashes` from `printing.clj`. They hash
   lease requests and namespace names and call `content-hash` directly. `ledger-store`'s `printing.clj`
   keeps `plain-printing`, `plain-pr-str` and `plain-content-hash`, which the stores use for record bytes,
   file names and export key order.
3. `ledger.clj`: the controller's read, compare-and-set retry and listing. `ledger-reasons` and
   `store-failure` moved to `ledger-store`'s `refusal.clj`, because export and restore call them;
   `ledger-store.interface/store-failure` exposes it.
4. `all-entries` still reads every entry as a lease. A store shared with another caller would break it, so
   the job store keeps its own ledger directory.

### Anomaly keywords

`:anomalies.agent-environment/ledger-conflict`, `ledger-unavailable`, `invalid-input`,
`ledger-export-invalid` and `ledger-restore-conflict` keep their names, types and message texts. They are
data that callers match on, not a code shim, so they stay while the namespace that named the protocol goes.
`ledger-store` has its own catalog with the same five texts. Renaming the
keywords would be its own decision.

### `ledger-store.interface.faults`

Test support with four named operations, so tests outside the component do not reach into its internals:

1. `export-format`: the format number an export carries. Caller: `agent-environment`
   `ledger_transfer_test/later-format`.
2. `export-digest`: the digest an export carries for its records. Callers: `ledger_transfer_test/redigested`
   and `record-doubled`.
3. `rewrite-export!`: replace an export document with `(f document)`. Caller:
   `ledger_transfer_test/rewritten!`.
4. `journal-record-file`: the file of one revision of a key's journal chain. Caller:
   `projects/agent-environments` `journal_ledger_process_test`, which waits for a writer's records before
   killing it.

### Every file changed beyond namespace and require lines

1. `ledger_store/transfer.clj` and `history_transfer.clj`: the `misplaced?` parameter;
   `ledger/store-failure` became `refusal/store-failure`; one docstring names `ledger-store.journal`.
2. `ledger_store/printing.clj`: `stored-content-hashes` moved to `lease_digest.clj`; the namespace and
   `plain-content-hash` docstrings no longer describe lease digests.
3. `ledger_store/interface/protocol.clj`: the namespace docstring speaks of callers sharing a store, not of
   the controller, and says the keywords keep their names.
4. `ledger_store/journal.clj`, `disk.clj`, `chain_files.clj`: docstrings name sibling namespaces by their
   new names.
5. New in `ledger-store`: `interface.clj`, `refusal.clj`, `validation.clj`, `interface/faults.clj`, the
   message catalog and `deps.edn` (anomaly, content-hash, file-durability, messages, malli; no slingshot, so
   the plain-`try` exemption comments in the moved files stay true). `interface.clj` checks paths, stores and
   the placement check, refusing with the same `invalid-input` keyword.
6. `agent_environment/interface.clj`: the ledger functions delegate to `ledger-store`; names, arities,
   guards and docstrings unchanged.
7. `agent_environment/lease.clj`: gains `misplaced?`, and requires `lease-digest`.
8. `agent_environment/ledger.clj`: `ledger-reasons` and `store-failure` removed; the stratum autofix moved
   `entry` and `all-entries` to stratum 0.
9. `agent_environment/deps.edn`: `ledger-store` replaces `file-durability`, which only the stores used.
10. `audit-sink`: requires and `memory-ledger` calls point at `ledger-store`; its `deps.edn` drops
    `agent-environment`, which it used only for the ledger.
11. Wiring: `workspace.edn` and `projects/agent-environments/deps.edn` list `ledger-store`; root `deps.edn`
    adds its src, resources and test paths; `development/test/opt_in_profile_test.clj` lists it as an
    opt-in brick, so no default project may reach it.
12. Tests: see Testing Plan.

## Testing Plan

### Test splits

Store tests moved to `ledger-store` and may use its internals. Controller tests stayed in
`agent-environment` and use only `ledger-store`'s interface, protocol and faults namespaces.

1. `file_ledger_test` (11 tests): 9 to `ledger-store`; `test-a-restarted-controller-keeps-its-leases` and
   `test-racing-stores-lose-no-write` to `agent-environment` `file_ledger_controller_test`.
2. `journal_ledger_test` (20): 18 to `ledger-store`; `test-a-controller-over-the-journal-keeps-each-decision`
   and `test-racing-stores-lose-no-write` to `journal_ledger_controller_test`.
3. `history_transfer_test` (13): 12 to `ledger-store`; `test-a-controller-over-a-restored-history-serves-the-same-lease`
   to `history_transfer_controller_test`. `test-an-entry-filed-under-another-key-exports-but-does-not-restore`
   stays in `ledger-store` and is also copied to `history_transfer_controller_test`, to cover the check
   `agent-environment` passes. It is the one test kept in both places.
4. `ledger_transfer_test` (14): 7 store tests to `ledger-store` `transfer_test`; 7 controller tests stay.

The moved store tests call export and restore through `ledger-store`'s test `fixtures.clj`, which passes a
copy of the lease placement check over plain keys. `ledger-store` tests cannot require `agent-environment`.

### Counts

`clojure -M:poly test :all project:agent-environments brick:agent-environment:audit-sink:agent-worker:ledger-store`,
before on `main` and after on this branch:

| | Tests | Assertions | Namespaces |
|---|---|---|---|
| Before (`main` at 51cd64f99, without `ledger-store`) | 301 | 1221 | 37 |
| After (this head, with main merged in) | 314 | 1312 | 44 |

1. Each split file's moved and remaining tests add up to its count before: file ledger 9 + 2 = 11 (27 + 7 =
   34 assertions); journal 18 + 2 = 20 (98 + 9 = 107); history transfer 12 + 1 = 13 (70 + 4 = 74); ledger
   transfer 7 + 7 = 14 (29 + 42 = 71).
2. The difference is 13 tests and 91 assertions. Five tests and 39 assertions are #2795's new judge tests,
   merged from main. The other 8 tests and 52 assertions are this PR's: that copy (1 test, 2 assertions)
   and two new files, `ledger-store` `interface_test` (5 tests, 41 assertions) and `agent-environment`
   `ledger_seam_test` (2 tests, 9 assertions).
3. Every other namespace in `agent-environment`, `agent-worker` and `audit-sink` has the same counts as
   before. The same run with `latency`, which #2795 added to `agent-environment`'s dependencies, adds its
   7 tests and 67 assertions, all passing.

### New tests

1. `ledger-store` `interface_test`: for each of the memory, file and journal stores, compare-and-set (a
   write naming a stale or absent revision is a conflict), read-back and listing; the file and journal
   stores reopened over the same directory read the acknowledged entry and accept the next revision; invalid
   paths, stores and placement checks refused as `invalid-input`; export, restore and history restore
   placing entries by the check passed in.
2. `agent-environment` `ledger_seam_test`: the stores' refusals equal to `agent-environment`'s for the same
   reason (type, subtype and message), including a restore conflict; export refusing an entry whose
   request, or whose lease, names another key.

### Mutants

A script applied each mutant, ran the tests that cover it, and restored the file byte-identically, checked
by SHA-256. The baseline run passed (35 tests, 197 assertions). Every mutant failed at least one assertion;
none failed by a compile error.

| # | Mutant | File | Result |
|---|---|---|---|
| 1 | export ignores the placement check | `ai/miniforge/ledger_store/transfer.clj` | caught |
| 2 | restore ignores the placement check | `ai/miniforge/ledger_store/transfer.clj` | caught |
| 3 | history restore ignores the placement check | `ai/miniforge/ledger_store/history_transfer.clj` | caught |
| 4 | export accepts a placement check that is not a fn | `ai/miniforge/ledger_store/interface.clj` | caught |
| 5 | lease check ignores the request's key | `ai/miniforge/agent_environment/lease.clj` | caught |
| 6 | lease check ignores the lease's key | `ai/miniforge/agent_environment/lease.clj` | caught |
| 7 | agent-environment export passes no lease check | `ai/miniforge/agent_environment/interface.clj` | caught |
| 8 | agent-environment restore passes no lease check | `ai/miniforge/agent_environment/interface.clj` | caught |
| 9 | agent-environment history restore passes no lease check | `ai/miniforge/agent_environment/interface.clj` | caught |

### Other checks

1. `poly check`: OK.
2. clj-kondo on every changed Clojure file: 0 errors, 0 warnings.
3. stratum-lint: clean after the autofix. The autofix moved forms in `ledger.clj`, `ledger_seam_test.clj`,
   `ledger_store/validation.clj`, `fixtures.clj` and `history_transfer_test.clj`; that layout is committed.
4. The `agent-environments` integration tests (`file-ledger-process-test`, `journal-ledger-process-test`):
   3 tests, 20 assertions, 0 failures. `opt-in-profile-test`: 2 tests, 7 assertions, 0 failures.
5. The pre-commit hook passed on both commits. The branch was then rebased onto `main` at 51cd64f99, which
   resolved two require-block conflicts in `agent_environment/interface.clj` and `validation.clj`. Main was
   later merged in at 7bf78d7ea for #2795, the judge latency spans; its one conflict, in
   `agent_environment/deps.edn`, kept both changes (`latency` and `ledger-store`). Review then removed the
   compatibility namespace. Every check and count above, and the mutants, are from that last head.

## Size

`bb pr-budget` counts 1345 reportable lines, over the 600 ceiling. Nearly all of it is the move: the
split test files count as deleted from one file and added to another, and the new interface namespaces
restate the delegating functions. The only logic change is the placement parameter. Removing the
compatibility namespace took it from 1432 to 1346, and dropping an unused test fixture to 1345. Splitting the move
across PRs would leave two copies of
the protocol, which are two different protocols.

MINIFORGE_PR_BUDGET_OVERRIDE: 1345 reportable lines. A behavior-neutral move of the LedgerStore port, its stores and
export/restore into ledger-store, plus one parameter, the placement check; the move cannot be split without two copies
of the protocol.

## Deployment Plan

None. `ledger-store` is opt-in: only `projects/agent-environments` contains it, and the job service will.
Stored ledgers, exports and history exports keep their formats and bytes.

## Related Issues/PRs

1. Issue #2508: authenticated durable pilot job API. Its plan's store PR needs this component.
2. Next, stacked on this branch: `feat/job-store`, the job store on `ledger-store`.

## Checklist

- [x] Moved files moved with `git mv`
- [x] One logic change: the placement check as a parameter
- [x] Anomaly keywords unchanged
- [x] Protocol only in `ledger-store`; no compatibility namespace
- [x] Test counts reconciled
- [x] Placement-check mutants caught
- [ ] Copilot review addressed
