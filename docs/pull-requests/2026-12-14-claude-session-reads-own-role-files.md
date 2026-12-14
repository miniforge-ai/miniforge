<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a session reports only the role files it wrote

## Overview

After an agent session, `run-session` reads the role files under
`.miniforge/` (`plan.edn`, `implement.edn`, `verify.edn`, `review.edn`,
`release.edn`) and returns them as `:worktree-artifacts`. `.miniforge/` is
gitignored and nothing clears it, so a role file written by an earlier
session (an earlier redirect round, or an earlier phase) was returned as
the current session's output.

`run-session` now reads the role files before the session as well, and
returns only those the session wrote or changed.

## Motivation

Copilot's review of
[miniforge-ai/miniforge#2929](https://github.com/miniforge-ai/miniforge/pull/2929#discussion_r4907443385)
found the gap. The implementer's `normalize-llm-result` takes the worktree
role artifact ahead of the gated file fallback. On a redirect round, a
failed call (a rate limit, say) with an earlier round's
`.miniforge/implement.edn` still on disk therefore returned that artifact
as a successful result. #2929 stops a failed call from being promoted with
earlier rounds' files, but this path does not go through the files.

The implementer prompt asks the agent to write `implement.edn` when the
work is already implemented and as a recovery fallback, so any round that
writes one leaves it for every later round of the task. Across 70 dogfood
runs (478 implementer calls), no call took its result from the role file
(453 used the file fallback, 25 had no artifact). The hole has not fired
in dogfood yet; this closes it before it does.

## How this PR was made

1. Traced Copilot's finding: `run-session` reads all five role files after
   the body runs, and `result-boundary/normalize-llm-result` prefers the
   role's entry over the fallback.
2. First tried the fix inside #2929. Seven existing tests failed: each
   wrote the role file before the session and expected it back as the
   session's output, which is the behavior being removed. The change
   moved to this PR to keep #2929 small.
3. The seven tests now write the role file inside the session body, as an
   agent does. Two new cases cover the gap itself.
4. The pre-commit stratum autofix rewrites any file it touches.
   `artifact_session_error_test.clj` had no layer headings, so it gains
   stratum tags and two headings, and one test moves to the Layer 0
   group. That mechanical change is the first commit on its own, so the
   second commit holds only the fix. `artifact_session_capsule_test.clj` already had four layers on
   main (SL003), which the hook refuses. Its `capsule-cleanup-command` is
   now a literal, as in `artifact_session_interrupt_test.clj`, which moves
   its one Layer 3 test down to Layer 1.

## Changes in Detail

1. `artifact_session/readers.clj`: new `session-written-artifacts`
   (Layer 0). Given the role artifacts read before and after a session,
   it keeps those that differ.
2. `artifact_session.clj` `run-session`: reads the worktree role files
   before calling `body-fn`, reads them again after, and returns
   `session-written-artifacts` of the two as `:worktree-artifacts`. The
   docstring says so.
3. `artifact_session_test.clj`, `artifact_session_error_test.clj`,
   `artifact_session_capsule_test.clj`: the seven tests that pre-wrote a
   role file now write it in the session body.
4. `artifact_session_error_test.clj`: new
   `with-session-leaves-out-an-earlier-sessions-role-file-test`. An
   `implement.edn` already on disk is not reported when the session writes
   nothing, and is reported with its new content when the session
   rewrites it.
5. Stratum changes in the two test files, described in step 4 above. No
   test logic changes there.

### Behavior changes

- A role file the session left unchanged is no longer in
  `:worktree-artifacts`. For the implementer, a failed call with an
  earlier round's `implement.edn` on disk now ends as an error. A
  successful call that writes no role file falls through to the MCP
  artifact and the gated file fallback, as a first round with no role
  file does.
- A session that rewrites a role file with identical content counts as
  not having written it, and its result falls through the same way.
- Capsule mode runs five more `cat` commands through the executor per
  session, one per role, before the body.
- A malformed role file left by an earlier session logs its parse
  warning twice, once per read.
- An earlier role file whose `*created-at` string looks like an instant
  but does not parse reads as the current time on each read, so it counts
  as changed and stays in. This is the existing parse fallback in
  `parsing/parse-uuid-strings`.

## What this does not change

- Role files are not deleted. The runtime only stops reporting an
  unchanged one as new output.
- The no-artifact WARN: a role file on disk still counts as "a file
  existed" (`any-file-existed?`), so an earlier session's file still
  suppresses `:warn/no-artifact-found`, as before. The INFO "MCP artifact
  not submitted" no longer fires for such a file.

## Testing Plan

- New regression test fails without the source change (1 failure) and
  passes with it.
- Full `agent` component suite: 64 namespaces, 657 tests, 3210
  assertions, 0 failures.
- Targeted: the eight `artifact-session-*` namespaces plus
  `implementer-test` and the planner tests, 164 tests, 844 assertions,
  0 failures.
- clj-kondo: 0 errors, 0 warnings. stratum-lint: clean; each changed file
  is a `--fix` fixed point.

## Deployment Plan

No configuration or migration. Takes effect on the next run.

## Related Issues/PRs

- [miniforge-ai/miniforge#2929](https://github.com/miniforge-ai/miniforge/pull/2929):
  a failed implementer call is not promoted with earlier rounds' files.
  This PR answers its third Copilot thread.

## Checklist

- [x] Regression test for an earlier session's role file
- [x] Seven tests updated to write role files inside the session
- [x] Pre-existing SL003 in the capsule test cleared
- [x] clj-kondo and stratum-lint clean
- [x] PR doc
