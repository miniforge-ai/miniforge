<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(artifact): a conformance fixture for artifact stores

## Overview

`artifact/run-store-conformance` checks any `ArtifactStore` against what the protocol
promises. Both bundled stores pass every check they can run. Part of #2734 (delivery item 5
of the contract).

## Motivation

The hosting-target contract gives each port a fixture that an adapter's owner can run.
`ArtifactStore` had none. Its promises were tested by a private test that runs only on the
two bundled stores.

## Layer

Domain, in the `artifact` component.

## Changes in Detail

1. `store_conformance.clj` is new, with its helpers in `store_conformance/trial.clj`. It has
   nine checks.
   1. An artifact that was never saved is not there.
   2. A saved artifact loads as it was saved, one with a nil field included.
   3. A second save returns the id too, and replaces everything but the links, the type
      and the version included. Those of
      both saves are listed, and one that both give is listed once.
   4. A query finds what matches and nothing else, once each and whole, in a vector.
   5. A link is added to the ones both sides list, once each, however often it is made.
      The ones a save gave are still listed. A list of links is a vector. A later save of
      either artifact keeps its links.
   6. A refused link changes nothing, and the links already there stay.
   7. A store opened next has every change that `close` confirmed: replacements, and the
      links that saves gave as well as those that `link` made, before the last save or
      after it. Its own `close`, with no change to keep, returns true too.
   8. A store cut off from its storage does not say it kept a save. This needs the
      `:disconnect!` hook.
   9. Another identity can neither replace an artifact, nor add to its links, nor save
      one. This needs the `:save-as-other!` hook.
2. `artifact` interface: `run-store-conformance` and `save-refused`.
3. `artifact_store_conformance_test.clj` runs the fixture on both bundled stores over a real
   directory. Checks 2 to 7 cover the three tests of `store_promises_test.clj`, which the
   next PR for #2734 deletes. Deleting it here would exceed the PR size limit.
4. `hosting-target-contract.md` describes the fixture.

### Decisions

1. **Check 8 accepts a save that throws.** The protocol does not say how a store reports
   a change it could not store. It says only that `close` returns true when all were kept.
2. **The Datalevin store does not run check 8.** It maps its file into memory, so deleting
   the file does not cut it off.

## Testing Plan

1. `store_conformance_test.clj`: a store that keeps every promise passes all nine checks. 43
   stores, each broken in one way, fail the checks of that fault and no others.
2. The project test: each bundled store passes every check it has the hooks for.
3. No result repeats an artifact's content, or what a store answered.
4. Each store that a check opens is closed once, when a save, a link or a hook throws or
   fails an assertion too.
5. A target may hold other artifacts before the checks. A query that finds one must list
   its links well too: in a vector, each once.

## Deployment Plan

Merge to main. No shipped code path calls the fixture.

## Related Issues/PRs

1. #2734: the contract, its ports and the suite.
2. #2979: the promises, and the two stores' fixes to keep them.
3. #3209: the publication storage fixture, whose shape this follows.

## Follow-ups

The suite command runs this fixture once its next needs join it.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
