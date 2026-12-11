<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): events, a page of a run's history after a cursor

## Overview

This PR adds `events` to the job service (#2508): a page of a run's event history after a cursor, oldest first, with
the cursor to pass next. A cursor is the number of events read and the run's history hash after them, so a reader
whose history is not the store's finds out instead of skipping or repeating events. Access answers exactly as
`inspect` does. It builds on #2821, the service core, which merged as 1be6d52ed.

## Motivation

The plan for #2508 puts the events operation in the service PR. It was split out of #2821 to keep each PR under
the 600-line budget. A consuming application follows a run by reading its events; the HTTP PR serves this as
`GET /v1/jobs/{run_id}/events`.

## Layer

Application. The `job-service` component only. Base branch: `main`.

1. Owning brick: `job-service`. Change kind: a new operation, a new config file, and a refactor of how shipped
   config loads. No other brick changes.
2. No new dependencies. `paging` uses `job-contract` (`Sha256Hex`) and `job-run` (`admit`, `next-history-hash`),
   both already dependencies.
3. Affected projects: `job-service` (alias `js`) and the development profile.

## Changes in Detail

1. `paging`: the `Cursor` and `Paging` schemas, `chain` (the history hash after each prefix of a run's history),
   `read-cursor`, `page`, and the shipped paging from `config/job-service/events.edn`.
2. `config`: reads a shipped EDN setting under one key and checks it against a schema, or answers the config's
   unreadable or invalid fault. `ceiling` now loads through it, and so does `paging`.
3. `service`: `readable`, the read-and-authorize steps `inspect` had, now shared by `inspect` and `events`; `events`
   itself; and `configured` fills in the shipped paging.
4. `interface`: `events` and its contract docstring; `Ports` takes an optional `:paging`.
5. Messages for `invalid-cursor`, `cursor-ahead`, `cursor-diverged`, and the paging config's two load faults.

## Design Notes

1. Position. Each event `job-run` records raises `:run/revision` by one, and refused events are not recorded, so a
   run at revision r has exactly r events. A cursor's position counts events read, and the last cursor of a full
   read equals the Job's `revision`.
2. Hash. The hash at position 0 is the admitted run's history hash; at p it is the fold of
   `job-run/next-history-hash` over the first p events. That is the chain `:run/history-hash` follows, so the last
   cursor's hash equals the Job's `history-hash`, and a test checks both. A position alone cannot tell a reader that
   the history it read is not the store's, for example after a restore from an older backup. With the hash, the
   mismatch is `cursor-diverged`, and the reader starts again from nil. A position past the end is `cursor-ahead`.
   The page's end is computed only once the position is known to be in range, so a cursor with a huge position
   answers `cursor-ahead` instead of overflowing.
3. `cursor-expired` cannot occur yet. The store keeps every event. Once retention drops old events, a cursor before
   the oldest kept event becomes `cursor-expired`. The interface docstring says so.
4. Access. `events` goes through `readable`, as `inspect` does: an unknown run and a run in another tenant answer
   `not-found`, a denied read answers `forbidden`, and neither carries an event. A test checks that `events` and
   `inspect` answer the same anomaly for five refused requests. The cursor is checked after access, so a caller
   without access learns nothing from its cursor.
5. An empty page means the reader has caught up; its cursor stays where it was. There is no `more?` flag: while a
   run is live its events keep coming, so a reader polls with its last cursor either way.
6. Page size. `config/job-service/events.edn` ships 100. The `Paging` schema caps it at 1000 so one answer stays
   small; `:paging` in the ports overrides it. Loading moved into `config` so the ceilings and paging share one
   read-and-check path and its faults.
7. Cost. Each page recomputes the hash chain over the whole history, one hash per event. That is cheap for runs of
   tens to hundreds of events. If histories grow long, the store can keep each event's hash beside it, since it
   already checks each stored link; the follow-ups list it.
8. Errors:

   | Refusal subtype | Anomaly type | Contract code |
   |---|---|---|
   | `invalid-cursor` | `:invalid-input` | `invalid-request` |
   | `cursor-ahead` | `:conflict` | `cursor-ahead` |
   | `cursor-diverged` | `:conflict` | `cursor-diverged` |

   Access refusals are `inspect`'s. A store's `history-broken` and a `port-failed` fault pass through with no
   `:job-service/error`, as in #2821.
9. Wire form. Events are `job-run` Event maps, internal EDN. The /v1 event record and the cursor's wire encoding
   belong in `job-contract`, with the HTTP PR.
10. Import graph within the component, all edges downward, no cycles:

    ```text
    interface -> service, ceiling, paging, refusal
    service   -> access, ceiling, injected, paging, refusal
    paging    -> config, refusal
    ceiling   -> config, refusal
    config    -> refusal
    access    -> injected, refusal
    injected  -> refusal
    refusal   -> anomaly, messages
    ```

## Testing Plan

1. `events_test`:
   1. Pages of two from the start, through an empty page, hold the first three events in order. The last cursor
      equals the Job's revision and history hash. A reader holding it gets only the event appended after. A
      principal granted reads of any run in the tenant reads the same pages.
   2. Cursors: the same cursor answers the same page; one past the end is `cursor-ahead`, and so is one at
      `Long/MAX_VALUE`, which must not overflow the page arithmetic; a wrong hash is `cursor-diverged`, at position 0
      too; a negative position and a missing hash are `invalid-request`.
   3. Access: for a same-tenant principal without read, another tenant's principal (with the run's id and an
      unknown one), an unknown principal and a malformed id, `events` answers exactly what `inspect` answers. A
      store whose history read throws gives `port-failed`.
   4. Paging: the shipped config validates and is the default; page sizes 0 and 1001 are `invalid-ports`.
2. `submit_test`'s ceiling rows now read through `config`, and a missing resource is `unreadable-ceilings`.
3. Counts after merging main at 1be6d52ed: 15 tests, 58 assertions, 0 failures for `job-service` (`poly test
   project:js brick:job-service`); poly check OK; the opt-in profile test 2 tests, 7 assertions; clj-kondo and
   stratum-lint clean.
4. Mutants: 21 of 21 caught, one per guard, by the same script as #2821: apply each mutant, run the three
   job-service test namespaces through the shared JVM lock, restore the file byte-identically (checked by SHA-256).
   All 21 ran on abe27e2cc after a passing baseline (15 tests, 56 assertions). The fix in 42b541aff touched only
   `paging`, so its 12 mutants, rows 1 to 12, ran again on 42b541aff and were caught.

   | # | Mutant | File | Result |
   |---|---|---|---|
   | 1 | page: a cursor past the end is not cursor-ahead | `ai/miniforge/job_service/paging.clj` | caught |
   | 2 | page: a cursor with another hash is not cursor-diverged | `ai/miniforge/job_service/paging.clj` | caught |
   | 3 | page: a nil cursor is checked against a hash | `ai/miniforge/job_service/paging.clj` | caught |
   | 4 | page: a page holds one more than the page size | `ai/miniforge/job_service/paging.clj` | caught |
   | 5 | page: the next cursor holds the hash at the old position | `ai/miniforge/job_service/paging.clj` | caught |
   | 6 | page: a nil cursor starts after the first event | `ai/miniforge/job_service/paging.clj` | caught |
   | 7 | chain: the chain skips the first event | `ai/miniforge/job_service/paging.clj` | caught |
   | 8 | read-cursor: a malformed cursor is read | `ai/miniforge/job_service/paging.clj` | caught |
   | 9 | Cursor: a negative position is accepted | `ai/miniforge/job_service/paging.clj` | caught |
   | 10 | Cursor: the history hash may be left out | `ai/miniforge/job_service/paging.clj` | caught |
   | 11 | Paging: no cap on the page size | `ai/miniforge/job_service/paging.clj` | caught |
   | 12 | Paging: a page size of 0 is accepted | `ai/miniforge/job_service/paging.clj` | caught |
   | 13 | events: no access check | `ai/miniforge/job_service/service.clj` | caught |
   | 14 | events: the cursor is not checked | `ai/miniforge/job_service/service.clj` | caught |
   | 15 | events: the history read is called unwrapped | `ai/miniforge/job_service/service.clj` | caught |
   | 16 | readable: no authorization | `ai/miniforge/job_service/service.clj` | caught |
   | 17 | configured: the shipped paging is not the default | `ai/miniforge/job_service/service.clj` | caught |
   | 18 | Ports: paging is not checked | `ai/miniforge/job_service/interface.clj` | caught |
   | 19 | read-edn: the top-level key is not read | `ai/miniforge/job_service/config.clj` | caught |
   | 20 | checked: an invalid value passes | `ai/miniforge/job_service/config.clj` | caught |
   | 21 | read-edn: an unreadable source throws | `ai/miniforge/job_service/config.clj` | caught |

## Size

`bb pr-budget` against main counts 306 reportable lines, under the 600 ceiling. The commits count 82, 117, 105 and 12;
the two doc commits count 0. Two merges, of #2821's head and then of main after #2821 merged, add none of
this PR's own lines.

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project.

## Follow-ups

1. HTTP PR: the /v1 event record and the cursor's wire encoding in `job-contract`.
2. When retention exists: `cursor-expired` for a cursor before the oldest kept event.
3. If histories grow long: the store keeps each event's history hash, so a page need not recompute the chain.

## Rules Review Notes

1. Each new source namespace ends with a REPL `(comment …)` block (210).
2. The config read keeps the `refusal/caught?` `try+` selector from #2821 (211).

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Builds on #2821, the job service core (merged).

## Checklist

- [x] Events, cursor, paging config and tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
