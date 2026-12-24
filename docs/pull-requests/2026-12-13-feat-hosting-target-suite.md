<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: one command runs the hosting-target suite against a target file

## Overview

`bb qualify hosting-target/conformance <target-file>` runs every need's conformance
fixture against one hosting target and writes one qualification report. Part of #2734
(delivery item 8 of the contract).

## Motivation

Each need's fixture runs only from tests today. A target's owner has no command to run
them all against their own adapters, and no report that says which adapter each result
is about.

## Layer

Application: a new component, `hosting-target`, over the fixtures' interfaces and
`qualification`. Only the `qualification` project contains it. No shipped product does.

## Changes in Detail

1. `hosting-target` component:
   1. `needs.clj`: the contract's needs, with each need's fixture and the checks it
      reports.
   2. `target.clj`: reads a target file and loads the adapters it names.
   3. `suite.clj`: the gate, one criterion per check, and the run. Each need's adapter
      opens in an empty directory of its own.
   4. `local.clj`: miniforge's local adapters. The key file for now.
2. `bb-qualify`: a gate's registry entry can name arguments in `:args`. The launcher
   passes them on, and refuses too few or too many with the gate's usage. A gate without
   `:args` still takes none.
3. `resources/qualification/hosting-targets/local.edn`: the local target.
4. `hosting-target-contract.md`: how the command, a target file and an owner's adapters
   work.
5. The `qualification` project gets an `:integration` alias and a `project-test-roots`
   entry, so `bb test:integration` runs its tests. The CI step's comment now points at
   `project-test-roots` instead of repeating the list.

### Decisions

1. **Needs without a fixture keep the gate from passing.** Only key custody and the audit
   sink have one on main. The cluster's fixture needs a cluster, and the others are in
   review. Each of those needs has one criterion that is never run.
2. **The suite lists the checks itself.** A fixture that stops reporting a check then
   leaves an unrun criterion instead of a shorter report. A test compares the list with
   each fixture.
3. **A report says whose adapter it ran.** That comes from the adapter's namespace, not
   from the target file.
4. **`requiring-resolve` loads the adapters.** They are the owner's code, which miniforge
   cannot require. An adapter that cannot be loaded, or a name that holds no function, is
   refused before anything runs.
5. **Each need's adapter gets a directory of its own.** The contract promises an empty
   one, and adapters that shared one could see or overwrite each other's files.

## Testing Plan

1. `hosting-target`: 2 tests. Target files that cannot be used run nothing, and each
   need's fixture reports the checks it declares.
2. The `qualification` project: 5 tests that run the suite on a target. They sync real
   files to disk, which takes over 100 ms, so they are project tests, not component tests
   (rule 310). They cover the local target, an owner's adapters, each in an empty directory
   of its own, a target that lets a key be exported, and adapters that throw or fail an
   assertion when opened. A canary secret appears in no report. Giving every need the same
   directory again fails the owner test. A `development/test` test pins that
   `bb test:integration` finds them.
3. `bb-qualify`: a gate that takes an argument, with the right number, too few and too
   many.
4. 28 mutations of the suite's source; 27 caught. The survivor changes the command that
   `qualify!`'s one-argument form records. Only `-main` uses that form, and no test runs
   it to a report.
5. By hand: the command on the local target reports 3 of 14 criteria passed, 11 unrun,
   verdict incomplete, and exits 1.

## Deployment Plan

Merge to main. Nothing runs the command by itself.

## Known Limits

1. The local key file's two access checks are unrun. Trying the key as another identity
   needs a second user or a pod, which comes with the cluster's adapter.
2. The local audit sink joins the local target with its directory adapter (#2799).

## Related Issues/PRs

1. #2734: the contract, its ports and this suite.
2. #2799, #2961: the next adapters and fixtures to join it.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
