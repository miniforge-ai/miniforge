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
   3. `suite.clj`: the gate, one criterion per check, and the run.
   4. `local.clj`: miniforge's local adapters. The key file for now.
2. `bb-qualify`: a gate's registry entry can name arguments in `:args`. The launcher
   passes them on, and refuses too few or too many with the gate's usage. A gate without
   `:args` still takes none.
3. `resources/qualification/hosting-targets/local.edn`: the local target.
4. `hosting-target-contract.md`: how the command, a target file and an owner's adapters
   work.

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
   cannot require. An adapter that cannot be loaded is refused before anything runs.

## Testing Plan

1. `hosting-target`: 7 tests. They cover the local target, an owner's adapters, a target
   that lets a key be exported, an adapter that does not open, and target files that
   cannot be used. A canary secret appears in no report.
2. `bb-qualify`: a gate that takes an argument, with the right number, too few and too
   many.
3. 30 mutations of the changed lines, all caught.
4. By hand: the command on the local target reports 3 of 14 criteria passed, 11 unrun,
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
