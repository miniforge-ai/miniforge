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

Two places did that promotion: the implementer agent's own file
collection, and the implement phase's curator, which runs on a failed
call too. Both are closed here. A turn that ended in an exception is now
treated as a cut turn: it is retried, and the curator does not run on it.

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

With the agent fixed alone, the phase would still promote those files.
`enter-implement` runs the curator on a failed call (it skips only a
cancelled turn, a cut turn and an infra timeout), and the curator
collects the task's whole change since its base. It would return
success, and the phase would pass the earlier rounds' files to verify as
a degraded handoff.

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
5. Copilot's review of the first push found the curator path above. The
   agent now marks the error of a failed call that produced nothing
   (`:implementer/wrote-nothing?`), and `enter-implement` skips the curator
   for it, as it already does for a cut turn (`:implementer/cut-by`). The
   implementer's own error then stands, so a rate-limit notice reaches
   `leave-implement` and the runner as written. A phase test checks both,
   and fails on the code without the change (6 failures).
6. Copilot's review of the second push found one more path: when the
   submission-recovery turn throws, `invoke-with-llm` returned the
   recovery's error without either mark, so the curator ran. A check of the
   session's writes after the throw was rejected: the throw may be the
   stall watchdog's interrupt, the thread can still be flagged, and the git
   call that check needs would then throw too. The third push marked that
   error as a cut turn (`:implementer/cut-by :recovery-threw`).
7. Copilot's review of the third push found the same gap one level up:
   when the primary turn throws, the agent boundary
   (`protocols/impl/specialized.clj`) turns the throw into an error with
   neither mark, and the curator ran. Instead of a fourth mark, the cut-turn
   check now covers every thrown turn. An error built from a throwable
   carries `:exception/class` (`response/builder.clj`), and only three
   places build an implementer error that way: the agent boundary, the
   recovery turn's catch, and `enter-implement`'s own catch. Each is a turn
   that stopped before it finished, so `turn-cut-in-result?` reads
   `:exception/class` beside `:implementer/cut-by`, and the
   `:recovery-threw` mark is removed. The LLM client throws only for
   interrupts and process or IO failures; a rate-limit or timeout comes back
   as an error response, so it keeps its own handling. A thrown turn's
   files, if any, may be partial; they stay in the task's tree for the next
   round's curator. The new phase test fails on the code without the
   `turn-cut-in-result?` change (7 failures).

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
   The final `:else` branch of `invoke-with-llm` (the call failed and
   produced no artifact, even after the recovery turn) adds
   `:implementer/wrote-nothing? true` to the error's `:data`. The
   `recovery-threw` branch's comment says its error is read as a cut turn.
3. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/implement_result.clj`:
   new `wrote-nothing-in-result?` (Layer 0) reads that mark.
   `turn-cut-in-result?` is also true when the error's `:data` carries
   `:exception/class`.
4. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/implement.clj`:
   `enter-implement` skips the curator when `wrote-nothing-in-result?`
   holds, and keeps the implementer's error, beside the cut-turn and
   infra-timeout cases. The two cut-turn comments name an exception as a
   cut.
5. `components/agent/test/ai/miniforge/agent/implementer_test.clj`:
   factories `llm-error-response`, `created-file` and `collected-artifact`
   (the shape `synthetic-artifact` builds), a helper
   `invoke-with-collected-files`, and three `testing` blocks in
   `implementer-invoke-test`:
   - A failed call that wrote nothing, with earlier rounds' files in the
     worktree, returns an error with no `:code/files` and with
     `:implementer/wrote-nothing?`; the recovery turn runs and is refused
     too; no file-artifact fallback is logged.
   - A failed call whose recovery turn throws returns an error that keeps
     the exception's class, with no `:code/files`.
   - A failed call (adaptive timeout) that wrote a file returns success
     with the task's whole change, the earlier round's file included.
6. `components/phase-software-factory/test/ai/miniforge/phase_software_factory/implement_retry_test.clj`:
   a factory `wrote-nothing-error` and
   `a-failed-call-that-wrote-nothing-is-not-curated-test`. With partial
   files or none in the task's tree, the curator is not called and the
   implementer's error stands. With a rate-limit notice, `leave-implement`
   ends the phase `:failed` with the `:implement/rate-limited` verdict,
   where the curator's empty diff gave `:implement/empty-diff`.
7. `components/phase-software-factory/test/ai/miniforge/phase_software_factory/implement_test.clj`:
   `implement-retries-a-thrown-turn-without-curating-it-test`: an
   implementer whose call throws, with earlier rounds' files in the task's
   tree and with none. The curator is not called, the thrown error stands,
   no degraded handoff is made, and the phase is retried.

### Behavior changes

- A failed call that wrote nothing now ends implement with the
  implementer's own error, uncurated, on every round. On a first round,
  such a call used to reach the curator, which found an empty diff: the
  phase ended with the terminal `:implement/empty-diff` verdict and the
  curator's message, and recorded the `:curator-rejected` termination
  reason. Now a rate-limit notice ends it with `:implement/rate-limited`.
  Any other error fails the implement gates, which fail closed on the
  missing output, so it ends with `:repair-requested` (or `:exhausted`
  without an `:on-fail` phase), and the termination reason is `:normal`.
- A turn that throws, in the primary call or the recovery turn, is
  retried as a cut turn, uncurated, within the iteration budget. It used
  to reach the curator: on a first round with nothing on disk it ended
  with the terminal `:implement/empty-diff`; with earlier rounds' files on
  disk it promoted them to verify unchanged. A throw that recurs on every
  round now uses the iteration budget before the phase fails. An exception
  that escapes the agent boundary is caught by `enter-implement` itself as
  a failure with no status; it ends the phase `:failed`, uncurated, where
  the curator could promote earlier rounds' files.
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

When the recovery turn throws, the result carries the recovery's error,
not the primary turn's, as before. A primary turn's rate-limit notice is
then not seen by `leave-implement`, and the round is retried until the
iteration budget runs out.

The weekly-limit notice is classified as a rate limit by
[#2934](https://github.com/miniforge-ai/miniforge/pull/2934), not here.

A role file from an earlier session (`.miniforge/implement.edn` is
gitignored and is never cleared) is still read as this session's output.
On a failed call, that file can still make the result usable. The fix
belongs in the session reader shared by every role, and is a separate PR.

Files the agent commits during a failed session are not counted as its
writes: the session-scoped collector compares uncommitted paths. Such a
call ends as a failed call; the commit stays in the task's tree, and the
next successful round collects it with the task's whole change. The
implementer prompt does not ask the agent to commit.

## Testing Plan

1. `implement-test`, `implement-retry-test` and `implementer-test`:
   106 tests, 602 assertions, 0 failures.
2. The new tests against the code without this PR's source changes:
   `implement-retry-test` and `implementer-test`, 7 failures, as expected.
   The thrown-turn test against the code without the
   `turn-cut-in-result?` change: 7 failures.
3. All 100 test namespaces of `components/agent` and
   `components/phase-software-factory`: 1032 tests, 4647 assertions,
   0 failures.
4. clj-kondo and stratum-lint on the changed files: clean; each file is a
   fixed point of `stratum-lint --fix`.

## Deployment Plan

Merges to main. The next run built from main uses it. No configuration
change.

## Related Issues/PRs

1. [#2661](https://github.com/miniforge-ai/miniforge/pull/2661): a max-turns
   cut is detected and retried, not promoted.
2. [#2806](https://github.com/miniforge-ai/miniforge/pull/2806): the DAG keeps
   verify's rate-limit judgement.
3. [#2934](https://github.com/miniforge-ai/miniforge/pull/2934): the weekly
   usage-limit notice is classified as a rate limit.

## Checklist

1. [x] Tests added and passing.
2. [x] New test fails on main's code.
3. [x] PR doc added.
