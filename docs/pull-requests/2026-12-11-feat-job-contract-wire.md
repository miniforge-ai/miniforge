<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-contract): the /v1 records and schema documents the HTTP base sends

## Overview

This PR adds what `job-contract` lacked for the HTTP base of #2508: two error codes, four response records, the
events cursor's wire form, `job-run`'s projection of an event onto the contract, and a JSON Schema document for
each /v1 body with the digests `GET /v1` lists. No route exists yet; the HTTP base PR serves these.

## Motivation

The approved design for the HTTP base needs:

1. An `internal` code for a fault on the service's side and a `timeout` code for a request the service did not
   answer in time. The closed code list had neither.
2. Bodies for `GET /v1/workflows`, a submit replay the caller may no longer read, and a page of events.
3. A cursor a client passes back as one opaque query parameter.
4. `GET /v1/schemas/{name}` and the `schema_digests` of `GET /v1`, which need a document per body.

## Layer

Domain contract: `job-contract`, plus one projection in `job-run`. Base branch: `main`. No new dependencies; the
JSON Schema output comes from `malli.json-schema`, part of Malli, which `job-contract` already uses.

1. Owning bricks: `job-contract`, `job-run`.
2. Affected projects: `job-service` (alias `js`) and the development profile.

## Changes in Detail

1. `record`:
   1. `error-codes` gains `internal` and `timeout`.
   2. `JobRef`, closed: `{:run-id uuid}`.
   3. `Workflows`, closed: `{:workflows [WorkflowDescriptor]}`, an object so a minor revision can add fields.
   4. `Timestamp` documents itself as a `date-time` string.
2. `history` (new):
   1. `Event`, closed: dimension, the state entered, time, and the optional control id, kind, decision and
      candidate hash. The state must be one of its dimension's states.
   2. `EventsPage`, closed: `{:events [Event] :cursor Cursor}`.
   3. `cursor` and `read-cursor`: a cursor is `<position>.<history_hash>`, the position in decimal without
      leading zeros, at most 18 digits so it reads as a long, and the hash 64 lowercase hex. `read-cursor` refuses
      any other text as `invalid-input`, with no part of the text in the refusal.
3. `schema`: `Cursor`; the JSON value schema's registry key is now the string `json-value` and its number branch
   documents itself as `number`, so no document names an internal namespace or an infinite bound.
4. `document` (new): a body schema's JSON Schema document as canonical JSON text: draft-07, property, required
   and enum names in snake_case, `\A…\z` patterns rewritten to ECMA-262 `^…$`, and every map's keys sorted.
5. `schemas` (new): the documents of the eight /v1 bodies by name, each generated once; `descriptor`, the
   `ServiceDescriptor` with each document's SHA-256 hex; `schema-document`, a document by name or `not-found`.
6. `interface`: `JobRef`, `Workflows`, `Event`, `EventsPage`, `Cursor`, `cursor`, `read-cursor`,
   `service-descriptor` and `schema-document`.
7. `job-run`: `event-record` projects a recorded event onto `Event`, refusing an event of another shape.
8. Messages: `invalid-cursor`, `unknown-schema` and `state-outside-dimension`.

## Design Notes

1. The cursor is opaque to clients but checked as data: a client must pass back exactly what it was given. The
   service, not the contract, decides whether a well-formed cursor matches the run's history
   (`cursor-diverged`, `cursor-ahead`).
2. Cross-field rules are server-side only. JSON Schema cannot state what a schema checks with a function: which
   payload fields a control kind takes, that an event's state belongs to its dimension, that a number is finite,
   that text is not blank. A document leaves those open, and the service checks them; the `schema-document`
   docstring says so.
3. Digests. A document's digest is the SHA-256 of the exact UTF-8 text served, so a client can check what it
   fetched. Keys are sorted, so the text changes only when the schema does.
4. A `JobRef` names a run the caller may no longer read. Only the principal that submitted can receive one: the
   job service scopes each Idempotency-Key to the tenant and principal it authenticated, so another caller's
   replay of the same key creates its own run.
5. `timeout` is distinct from `internal` because a submit that timed out may still create its run; the HTTP base
   tells the caller that a retry with the same Idempotency-Key replays it.

## Testing Plan

1. `record_test`: round trips of `JobRef`, `Workflows`, `Event` and `EventsPage`; an event's wire spelling; an
   event whose state is not one of its dimension's, or with an undeclared field, a workflow list without its
   workflows, and a job ref, workflow list or events page with a field added are refused on write; cursor spelling; a
   cursor reads back to its
   position and hash, the largest 18-digit position included; nil, empty, leading-zero, 19-digit and short-hash
   cursors are refused with empty data and a message that does not quote them; a read position is a `Long`.
2. `document_test`: a closed map's document, exact text; a `\A…\z` pattern becomes `^…$`; a timestamp is a
   `date-time` string; the JSON value document has a plain `number` and no internal name or infinite bound.
3. `schemas_test`: the descriptor lists all eight documents with the SHA-256 of the text served; an unknown name is
   `not-found` naming only the name asked for; the job document's properties are exactly a written Job's keys;
   control-request names are snake_case; every document has ECMA patterns, no `Infinity`, no internal name, and
   sorted keys; a document's pattern accepts and refuses what the contract does.
4. `job-run` `projection_test`: every event of a published run and a queued decision projects to an `Event` the
   contract writes; an event of another shape is refused.
5. Counts (before the review fixes): 57 tests, 596 assertions, 0 failures across every job-contract and job-run test
  namespace, run in
   one JVM through the shared lock.
6. Review fixes. A fresh reviewer found that nothing tested the closed `JobRef`, `Workflows` and `EventsPage`, that
   no test checked a refusal's message for the text refused, and that a `BigInt` position would pass. Tests for
   each came with mutants 23 to 28; counts after them: 57 tests, 609 assertions, 0 failures.
7. Mutants: 28 of 28 caught. A script applies each mutant, reloads the job-contract and job-run namespaces, runs
   the affected test namespaces in one JVM through the shared lock, and restores the file byte-identically (checked
   by SHA-256), after a baseline with no failures. Mutants 4 and 6 survived the first run; the tests that a
   workflow list needs its workflows and that an event takes no undeclared field came with the fix, and a rerun
   caught both. Files are under `components/job-contract/src/ai/miniforge/job_contract/` unless they name
   `job_run/`.

   | # | Mutant | File | Result |
   |---|---|---|---|
   | 1 | error-codes: no internal code | `record.clj` | caught |
   | 2 | error-codes: no timeout code | `record.clj` | caught |
   | 3 | JobRef: the run id is any string | `record.clj` | caught |
   | 4 | Workflows: a bare list | `record.clj` | caught after its test was added |
   | 5 | Event: any state in any dimension | `history.clj` | caught |
   | 6 | Event: closed map opened | `history.clj` | caught after its test was added |
   | 7 | Cursor: leading zeros accepted | `schema.clj` | caught |
   | 8 | Cursor: 19 digits accepted | `schema.clj` | caught |
   | 9 | read-cursor: the hash keeps the dot | `history.clj` | caught |
   | 10 | read-cursor: any string is read | `history.clj` | caught |
   | 11 | cursor: no separator | `history.clj` | caught |
   | 12 | wire-node: property names stay kebab-case | `document.clj` | caught |
   | 13 | wire-node: required names stay kebab-case | `document.clj` | caught |
   | 14 | wire-node: enum values stay kebab-case | `document.clj` | caught |
   | 15 | ecma-pattern: \A kept | `document.clj` | caught |
   | 16 | canonical: keys not sorted | `document.clj` | caught |
   | 17 | descriptor: digests of other text | `schemas.clj` | caught |
   | 18 | schema-document: unknown name answers empty text | `schemas.clj` | caught |
   | 19 | Timestamp: no date-time document | `record.clj` | caught |
   | 20 | Json: infinite bounds in the document | `schema.clj` | caught |
   | 21 | event projection: keys keep their namespace | `job_run/projection.clj` | caught |
   | 22 | event-record: no shape check | `job_run/interface.clj` | caught |
   | 23 | JobRef: closed map opened | `record.clj` | caught |
   | 24 | Workflows: closed map opened | `record.clj` | caught |
   | 25 | EventsPage: closed map opened | `history.clj` | caught |
   | 26 | read-cursor: the message quotes the text | `history.clj` | caught |
   | 27 | schema-document: the message quotes the name | `schemas.clj` | caught |
   | 28 | read-cursor: the position is a BigInt | `history.clj` | caught |

## Size

445 reportable lines of 600, by `bb pr-budget`. Five commits, each under 200: the codes and records (116), the
cursor and event projection (78), the schema documents (140), the schema catalog with this doc (133), and the
review fixes (28).

## Deployment Plan

Nothing deploys. The bricks are reached only through the opt-in `job-service` project.

## Follow-ups

1. `job-service` describe/schema PR: serve `service-descriptor` and `schema-document` after authentication, and
   answer events as `EventsPage` with the wire cursor.

## Rules Review Notes

1. Validation at boundaries (004): every record is checked by its closed schema on write and on read; a cursor is
   read once, by `read-cursor`.
2. Exceptions as data (005): no new catch. A refused write or read, an unknown schema name and a malformed cursor
   are anomaly values.
3. Named constants (006): the JSON Schema dialect, the schema names and tests' largest cursor position are named.
4. No dead code (008): each new var is reached from the interface or a test of it.
5. Localization (050): three new system messages; no user-facing text.
6. Stratified design (210): each new namespace has at most three layers; `schemas` sits above `document` and the
   records it renders.
7. Documentation (600): namespace docstrings are five lines or fewer; `schema-document` states that cross-field
   rules stay server-side.
8. Babashka: the new code uses `MessageDigest`, `StandardCharsets` and `Pattern`, which babashka exposes; the
   pre-commit GraalVM check loads the interface.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.

## Checklist

- [x] Codes, records, cursor, event projection, schema documents
- [ ] CI green, Copilot threads resolved, squash-merged
