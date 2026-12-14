<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: keep pipeline runs on disk, each with one owner at a time

## Layer

`pipeline-run-store`: files and locks, on top of the state model. Nothing uses it yet.

## Overview

`open-store` names a directory. `start-run!` begins a run there and owns it. `resume-run!` owns an unfinished run whose
process died. `update-run!` changes the state of an owned run and returns once the change is on disk.

## Motivation

Second part of #2424. A run must survive its process, and two processes must never advance the same run.

## Changes in Detail

1. `owner-lock`: a file lock per run, held from the claim to the release.
   1. The operating system releases it when the process dies. A second claim is refused at once, without waiting.
   2. A JVM that holds the lock never opens the file again. Closing any channel on a file drops the process's locks on
      it, so a refused second claim would otherwise release the first.
2. `record`: one run's state in the `ledger-store` file ledger. That store replaces a record atomically, forces it to
   disk, and refuses a write that names an old revision. `record` adds the schema check in both directions. A record
   that has lost its state is refused, not taken for a run that does not exist.
3. `store`: the claims.
   1. A run is stored under its plan's run id, so there is one per request key. A new run replaces one that has ended.
      An unfinished one is replaced only when the caller says so.
   2. `resume-run!` refuses another plan and another `:implementation`. The plan's hashes cover the pipeline, the
      environment as written and the inputs.
   3. An owner that released the run, or lost it, gets a `:conflict` for every later change. A change under way keeps
      the claim until it ends.
   4. Both claims refuse a value that is not what `pipeline-plan` admits, before its run id names a file. A plan whose
      run id was changed would otherwise have a lock of its own.
4. The directories are created private to their owner.
5. `ledger-store` leaves the list in `opt-in-profile-test`. It was on it because only opt-in projects used it, and
   Data Foundry will keep its runs there. The component deploys nothing and adds no library to a default project.

## Design Notes

1. The state is stored with `ledger-store`, not with the workflow checkpoint store. Both write through
   `file-durability`. The checkpoint store's paths, records and settings are the workflow engine's own, while
   `ledger-store` takes any key and value and checks revisions.
2. The workflow checkpoint lock was not reused either. It has 256 files for all runs and is held for one write. Held for
   a whole run, it would make two runs that share a file wait for each other.
3. A damaged state stops `start-run!` too, even with `:replace?`. Nobody can tell what that run had sent.
4. File locks hold within one machine. #2425 covers runs that move between machines.

## Testing Plan

1. `store-test` covers three groups.
   1. Claims: a refused claim, a released owner, a replaced run, a refused resume, and what a later owner finds.
   2. Files: a damaged file, a record without a state, a directory that takes no writes, and a link in a lock's place.
   3. A pending interrupt.
2. Checked by hand with two processes: the second was refused while the first lived, also after the first made a second
   claim of its own. The first was then killed with SIGKILL, and the second resumed its run with epoch 2. The gate for
   #2424 will repeat this.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2424 (tracker #2421), on top of the run-state PR.

## Checklist

- [x] A change is returned only once it is on disk.
- [x] A state that cannot be read is refused, and its file is left as it was.
- [x] A refused claim releases nothing.
