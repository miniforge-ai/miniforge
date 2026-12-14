<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a failed implementer call is not promoted with earlier rounds' files

## Overview

When the implementer's LLM call fails, the implement phase now succeeds
only if that session wrote files itself. Before this change, a failed call
on a redirect round passed as a successful implementation, carrying the
files that earlier rounds had already written.

## Motivation

`collect-session-artifact` first tries the promoted worktree artifact.
That artifact holds every file changed since the task base, so on a
redirect round it holds the earlier rounds' work. `normalize-llm-result`
then marks the result usable from that file artifact whether or not the
call succeeded.

Dogfood run 70 (n08-privacy-retention) hit the account's weekly usage
limit mid-run. Two later implement rounds each returned the limit notice:

```text
You've hit your weekly limit · resets Dec 13, 3pm (UTC)
implementer/file-artifact-fallback {:file-count 4, :tools-called []}
implementer/llm-called {:success false, :tokens 0, ... :artifact-source :file-fallback ...}
agent/invoke-completed {:role :implementer, :duration-ms 1285, :status :success}
✓ Phase :implement success (9.8s)
```

The agent did nothing, yet each round passed every implement gate and
started a verify round, which runs the full test suite (20 to 40 minutes
here). The same holds for any failed call on a redirect round: an
authentication error, a network failure, a CLI error.

## How this PR was made

1. Traced the run 70 log lines above to `collect-session-artifact` and
   `result-boundary/normalize-llm-result`.
2. Checked when a redirect round's tree is clean. Every phase boundary
   commits the task's work (`persist-workspace-at-phase-boundary!`), so a
   new session starts on a clean tree, and the session-scoped collector
   (`collect-written-files`) sees every file that session changes.
3. Gated the promoted artifact on the session's own writes when the call
   failed, at both places that collect it. The simpler option, marking any
   failed call unusable in `normalize-llm-result`, was rejected: a session
   cut by an adaptive timeout after writing files would lose that work.
   Returning only the session's own files for a failed call was rejected
   too: the artifact would then hold part of the task's change, while a
   successful call's holds all of it.
4. Wrote two tests, then ran the first against main's sources to confirm
   it fails there (4 failures: the refused turn returned `:status
   :success` with `src/earlier_round.clj`).

## Changes in Detail

1. `components/agent/src/ai/miniforge/agent/implementer/collect.clj`:
   - New private `collect-written-artifact` (Layer 0): the files this
     session wrote, measured against its pre-session snapshot. It is the
     written-files branch that `collect-session-artifact` already had,
     moved out unchanged.
   - `collect-session-artifact` takes a fifth argument, `call-succeeded?`.
     A successful call keeps today's order: the promoted artifact, then
     the written files. A failed call returns nothing unless the session
     wrote files; when it did, it returns the promoted artifact (the
     task's whole change), as a successful call would.
   - `normalize-implementer-result` passes `(llm/success? llm-result)`.
2. `components/agent/src/ai/miniforge/agent/implementer.clj`:
   `invoke-with-llm` and the max-turns branch of
   `recover-implementer-submission` each pass `llm/success?` of their own
   response.
3. `components/agent/test/ai/miniforge/agent/implementer_test.clj`:
   factories `llm-error-response`, `created-file` and `collected-artifact`
   (the shape `synthetic-artifact` builds), a helper
   `invoke-with-collected-files`, and two `testing` blocks in
   `implementer-invoke-test`:
   - A failed call that wrote nothing, with earlier rounds' files in the
     worktree, returns an error with no `:code/files`; the recovery turn
     runs and is refused too; no file-artifact fallback is logged.
   - A failed call (adaptive timeout) that wrote a file returns success
     with the task's whole change, the earlier round's file included.

### Behavior changes

- A failed call that wrote nothing now ends implement as an error. The
  phase handles it as it handles any failed implementer call.
- A cut turn's `:partial-files` (max-turns or max-total) lists nothing
  when the cut session wrote nothing. Before, it listed the earlier
  rounds' files. The field is diagnostic only; cut turns are not promoted
  either way.
- If the task's previous phase was not committed (the `:no-secrets` gate
  blocks the commit), a failed session that edits only files already
  dirty before it is treated as having written nothing. A successful call
  is not affected.

## What this does not change

A successful call that wrote nothing on a redirect round is still
collected with the task's whole change. `collect-worktree-files` documents
that as intended, and it is unchanged here.

The weekly-limit notice is still not classified as a rate limit. None of
the three limit patterns (`cli_output/rate-limited?`,
`implement_result.clj`, `patterns/core.clj`) match "You've hit your weekly
limit". That is a separate fix.

## Testing Plan

1. `ai.miniforge.agent.implementer-test` and
   `ai.miniforge.agent.implementer-extended-test`: 76 tests, 357
   assertions, 0 failures.
2. The new failed-call test against main's `collect.clj` and
   `implementer.clj`: 4 failures, as expected.
3. All 64 `components/agent` test namespaces: 645 tests, 3160 assertions,
   0 failures.
4. clj-kondo and stratum-lint on the changed files: clean.

## Deployment Plan

Merges to main. The next run built from main uses it. No configuration
change.

## Related Issues/PRs

1. #2661: a max-turns cut is detected and retried, not promoted.
2. #2806: the DAG keeps verify's rate-limit judgement.

## Checklist

1. [x] Tests added and passing.
2. [x] New test fails on main's code.
3. [x] PR doc added.
