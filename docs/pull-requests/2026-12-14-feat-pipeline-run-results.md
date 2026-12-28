<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: keep what each stage of a pipeline run produced

## Layer

`pipeline-run-store`: one file per stage attempt, next to the run's state. Nothing uses it yet.

## Overview

`end-attempt!` stores what a stage produced and then records that its attempt ended. `stage-result` reads it back, also
in a later process.

## Motivation

Third part of #2424. A resumed run must go on from the records its finished stages produced. Those records do not belong
in the run's state, which is rewritten at every step.

## Changes in Detail

1. `result`: a run's results, one `ledger-store` journal per attempt, under `results/<run id>/<execution id>/`.
   1. No record is ever replaced. When the result is on disk but the state could not be written, the owner can end the
      attempt again. Its result is then the journal's next record.
   2. The state holds the SHA-256 of the record that has the result. One that is missing or changed in any byte is
      refused when it is read.
   3. A result must read back from EDN as it was. A function, an object or `NaN` in a record is refused.
2. `store/end-attempt!` checks first that the attempt is the one running, so a stale owner leaves no file. The result is
   on disk before the state changes.
3. `start-run!` deletes the results of the execution it replaces, after the new state is on disk.
4. `ledger-store`'s journal reports a value that EDN cannot hold as an encoding failure, as its file ledger does. It
   called some of them write failures.

## Design Notes

1. A process can die between the two writes. The result is then on disk, but the state still has the attempt running. A
   later owner treats it as interrupted, as if the stage had not finished.
2. A run's results are kept until its next execution starts. A failure to delete them does not stop that execution. The
   one after it tries again.

## Testing Plan

`result-test`:

1. A later owner reads the same records, with their instants, decimals and sets.
2. A result that EDN cannot hold, or whose directory takes no file, leaves the attempt running and no file behind.
3. An attempt whose state could not be written, or whose end was malformed, ends when its owner tries again.
4. A stale attempt stores nothing, and neither does one of an execution that was replaced.
5. A changed, cut or deleted file is refused. A content hash would not see two of the changes: `1.0` gone from a set
   that has `1`, and an instant of another type.
6. A new execution deletes the results it replaces, and not those of another run.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2424 (tracker #2421), on top of the run-ownership PR.

## Checklist

- [x] No state names a result that was not on disk before it.
- [x] The records are not part of the state.
