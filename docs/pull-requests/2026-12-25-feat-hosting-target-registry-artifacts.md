<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: the hosting-target suite checks the image registry and artifact store

## Overview

`bb qualify hosting-target/conformance` now runs the image registry and artifact store
fixtures. Miniforge's local target names an adapter for the artifact store. The cluster is
the one need the suite does not run yet. Part of #2734.

## Motivation

Both fixtures exist, but a target's owner could not run them with the suite command. Each
need showed one row that never ran.

## Layer

Application: the `hosting-target` component, which only the `qualification` project
contains. No shipped product changes.

## Changes in Detail

1. `needs.clj`: the image registry gets its fixture's eleven checks, and the artifact store
   its nine.
2. `local.clj`: `artifact-store` opens the Transit store in a new folder for every check.
3. `local.edn` names it, and says why it names no image registry.
4. `hosting-target` and the `qualification` project depend on `registry-scope`.
5. `hosting-target-contract.md`: item 6 of the suite names what is left.
6. `store_promises_test.clj` is deleted. #3421's fixture checks the same promises on both
   bundled stores, and left the file only to stay within the PR size limit.
7. The artifact store fixture closes two gaps that a review of #3421 found. It fails a store
   that lists a link twice when one save gave it twice. It also fails a store that needs to
   read an artifact before it can change or find it. Right after a reopen, the fixture saves
   an artifact without links, saves it with new ones and a new version, or links two. Each
   of those is the first thing its store does. The result is read in that store and, once
   it says that it closed, in the next one. A query comes before any load too.

### Decisions

1. **The local target has no image registry adapter.** The local adapter,
   `registry-gateway`, stands in front of a registry that someone must start. The suite
   starts no services, so the need stays unrun there, and the report says that the target
   names no adapter.
2. **The local artifact store is the Transit one.** It needs no native library.

## Testing Plan

1. The local target's report: every artifact store check passes except
   `save-refused-to-others`, which needs another identity and did not run.
2. An owner's registry that lets anyone push and pull fails three checks by name:
   `outside-prefix-refused`, `altered-secret-refused` and `revoked-credential-refused`.
3. `interface_test.clj` already compares the checks each need declares with those its
   fixture reports. It now covers both needs.
4. `store_conformance_test.clj`: a faulty store for the first gap, which passed the fixture
   before this change. The second has 14. They lose links or keep an old version at the
   save, at the link or when they close, or show the artifact without its links until then.
   Or they do not say that they closed or linked, or find nothing they have not read. Each
   part of the new check, when left out, fails this test. The two bundled stores still pass
   every check they can run.

## Deployment Plan

Merge to main. Nothing calls the suite but the command.

## Related Issues/PRs

1. #2734: the contract and its delivery list.
2. #3421: the artifact store fixture.

## Follow-ups

The cluster joins the suite. Its owner-run gate already exists in the `agent-environments`
project.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
