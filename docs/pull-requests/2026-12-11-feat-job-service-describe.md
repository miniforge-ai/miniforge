<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): the descriptor, schema documents and wire event pages

## Overview

This PR gives the job service the operations behind `GET /v1` and `GET /v1/schemas/{name}`, and makes `events`
answer the contract's `EventsPage` with the wire cursor (#2508). Both new operations authenticate before they
answer, so every authentication decision stays in the service and the HTTP base never makes one.

## Motivation

The HTTP base passes each request's material to a service operation and writes the answer. `GET /v1` and
`GET /v1/schemas/{name}` had no operation, and `events` answered an internal page shape and cursor map that the
base would have had to translate, outside the service.

## Layer

Application: `job-service`. Stacked on #2839 and the job-contract PR, whose `service-descriptor`,
`schema-document`, `EventsPage`, `cursor` and `read-cursor` it uses, and on `job-run`'s `event-record`. No new
dependencies.

1. Owning brick: `job-service`.
2. Affected projects: `job-service` (alias `js`) and the development profile.

## Changes in Detail

1. `describe`: the contract's `ServiceDescriptor` for any principal the material authenticates to; else
   `not-authenticated`.
2. `schema`: the JSON Schema document named, as text, for any principal the material authenticates to. An unknown
   name is `not-found`, carrying only the name asked for.
3. `events` takes the cursor as the wire text a page answered, and answers an `EventsPage`: `Event` records and
   the next cursor as `<position>.<history_hash>`.
   1. `paging/read-cursor` reads the text through the contract; a malformed cursor is `invalid-request` carrying
      none of its text. The internal cursor map and its schema are gone.
   2. `paging/records` projects stored events through `job-run/event-record`. A stored event of another shape is
      an `unreadable-history` fault, since the store holds what the service wrote.
4. Messages for `unknown-schema` and `unreadable-history`.
5. `docs/architecture/job-service-api.md`: schema documents state shape only, and cross-field rules are checked on
   the server alone; the events cursor and the cost of reading a history in pages.

## Design Notes

1. Authenticate first. A caller that does not authenticate learns nothing, not even which schema names exist.
2. Cursor order. `events` checks access before the cursor, so a malformed cursor on a run the caller may not read
   answers `not-found`, as any request for that run does.
3. Events cost. Each page reads the run's whole history and hashes all of it to check the cursor, so reading n
   events in pages of p costs O(n²/p). The ADR states it.

## Testing Plan

1. `describe_test`: the descriptor and every listed document for four authenticated principals; an unknown name
   is `not-found` with only the name; material that does not authenticate is `not-authenticated` for a listed name
   and an unknown one.
2. `events_test`: pages are `EventsPage` values of `Event` records; the last cursor spells the Job's revision and
   history hash; a cursor past the end, up to the largest position a cursor spells, is `cursor-ahead`; a negative,
   hashless, empty, 19-digit or map cursor is `invalid-request` carrying only its code; a malformed cursor on a run
   the principal may not read is `not-found`; stored events project to records, and one of another shape is a
   fault carrying no event.
3. The job-service suite passed 22 tests and 132 assertions.
4. A cursor mutant returned the incoming position instead of the end of the page. The suite failed six
   assertions and terminated when the cursor stopped advancing.

## Size

221 reportable lines across two commits.

## Known Limits

Each event page reads and hashes the full stored history. A lost cursor requires resynchronizing from the
beginning. History retention and HTTP routing remain follow-up work.

## Deployment Plan

Nothing deploys.

## Follow-ups

1. HTTP base: route `GET /v1`, `GET /v1/schemas/{name}` and the events cursor query parameter to these.

## Rules Review Notes

1. Validation at boundaries (004): a cursor is read once, by the contract's `Cursor`, where the service takes it;
   the internal cursor map and its second schema are removed.
2. Exceptions as data (005): no new catch. A stored event of another shape is a fault value, not a throw.
3. Named constants (006): tests name the largest cursor position.
4. No dead code (008): `paging/Cursor` and the old `read-cursor` go with the map they checked.
5. Localization (050): two new system messages; no user-facing text.
6. Stratified design (210): `describe` and `schema` are layer 0 in `service.clj`. In `paging.clj`, `read-cursor`
   and `records` are layer 0, `projected-page` is layer 1, and `page` is layer 2.
7. Documentation (600): the ADR gains the two decisions; operation docstrings state answers and refusals.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. #2839: a denied submit answers as an unpublished workflow.

## Checklist

- [x] describe, schema, events as EventsPage
- [ ] CI green, Copilot threads resolved, squash-merged
