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

`run-session` now reads the role files' raw content before and after the
session, and parses and returns only those whose content the session
wrote or changed.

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
5. Copilot's review of the first push found that the first version
   compared parsed artifacts, and parsing is not repeatable: an
   instant-shaped `created-at` without a zone does not parse, and
   `parsing/parse-uuid-strings` reads it as the current time on each
   read, so an unchanged file counted as written. The comparison now runs
   on raw content, before parsing. Two more existing tests wrote a
   malformed role file before the session and expected its parse
   warning; they passed only because the pre-session read parsed it.
   They now write the file in the session body too.

## Changes in Detail

1. `artifact_session/readers.clj`:
   - New, Layer 0: `read-worktree-role-content` (host) and
     `read-capsule-role-content` (capsule, one `cat`) return a role file's
     raw content, or nil when it is missing or empty.
     `session-written-roles` returns the roles whose raw content differs
     between two reads. `read-roles` maps roles to what a reader returns,
     and replaces `collect-worktree-artifacts`.
   - New, Layer 1: `role-content-reader-for-mode`, the raw counterpart of
     `role-reader-for-mode`.
   - `read-worktree-artifact` and `read-capsule-worktree-artifact` parse
     what the content readers return, so the comparison and the parse
     read the same bytes. `read-capsule-worktree-artifact` moves to
     Layer 1. Parse warnings and paths are unchanged.
2. `artifact_session.clj` `run-session`: reads the raw role files before
   calling `body-fn` and again after, and parses only the roles in
   `session-written-roles` of the two into `:worktree-artifacts`. The
   docstring says so.
3. `artifact_session_test.clj`, `artifact_session_error_test.clj`,
   `artifact_session_capsule_test.clj`: the nine tests that pre-wrote a
   role file now write it in the session body.
4. `artifact_session_error_test.clj`: new
   `with-session-leaves-out-an-earlier-sessions-role-file-test`. An
   `implement.edn` already on disk is not reported when the session writes
   nothing, including when its `created-at` does not parse, and is
   reported with its new content when the session rewrites it.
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
  session, one per role, before the body, and one more for each role file
  the session wrote.
- A malformed role file left by an earlier session is not parsed, so it
  no longer logs a parse warning.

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
- The unparseable-`created-at` case fails against the first push's
  parsed comparison (1 failure) and passes with the raw one.
- Full `agent` component suite: 64 namespaces, 657 tests, 3211
  assertions, 0 failures.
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
- [x] Nine tests updated to write role files inside the session
- [x] Pre-existing SL003 in the capsule test cleared
- [x] clj-kondo and stratum-lint clean
- [x] PR doc
