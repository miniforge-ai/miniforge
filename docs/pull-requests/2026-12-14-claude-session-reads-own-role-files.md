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
wrote or changed. A role whose file could not be read before the session
is left out.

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
6. Copilot's review of the second push found that in capsule mode a
   failed read (the executor's `:exec-failed`, which has no `:data`)
   became nil, the same as a missing file. If the pre-session read failed
   and the later reads succeeded, an earlier session's unchanged
   `implement.edn` counted as written. The capsule read now runs
   `cat <file> 2>/dev/null || test ! -e <file>`, which exits 0 for a
   missing file, so a read counts only when the executor returns ok with
   exit 0; anything else is a failed read, marked `::unread` and logged.
   A role whose pre-session read failed is left out. Every executor runs
   a string command under `sh -c` and returns `:exit-code`
   (`oci_cli/container.clj`, `kubernetes_exec.clj`,
   `worktree/executor.clj`).
7. Copilot's review of the third push found the host-mode counterpart:
   `slurp` throws on a role-file path it cannot read (no permission, or a
   directory), and the baseline read now runs before the session body, so
   such a path aborted the turn before the agent ran. Main threw there
   too (`parse-edn-file` reads outside its `try`), but only after the
   session. The host reader now catches the `IOException`, logs it, and
   returns `::unread`, as the capsule reader does.
8. Merging main brought in
   [miniforge-ai/miniforge#2837](https://github.com/miniforge-ai/miniforge/pull/2837),
   which stops a session from collecting anything after a Cursor allowlist
   refusal. The merge commit keeps both changes: the before-and-after read
   runs only when the session collects (`collect?`).
9. Self-review after the merge found that the no-artifact WARN still used
   `any-file-existed?`, which is true for any role file on disk. An earlier
   session's file therefore still hid the WARN for a session that wrote
   nothing, the same gap this PR closes for `:worktree-artifacts`. The
   WARN now checks whether the session wrote a role file, and
   `any-worktree-files-exist?`, whose only caller this was, is removed.
   Two more tests wrote the role file before the session and expected no
   WARN; they now write it in the session body.
10. Copilot's review of the fifth push found that both readers still took
    "cannot tell" for "missing". `File.exists` is false for a file in a
    directory that cannot be searched, and `test ! -e` succeeds there too.
    A `.miniforge/` without search permission before the session therefore
    read as empty, and a session that restored the permission made an
    earlier `implement.edn` look written. The host reader now reads the
    file directly and treats only `NoSuchFileException` as missing; the
    capsule command treats a failed `cat` as a missing file only when
    `.miniforge/` is absent, or can be searched and has no such file.

## Changes in Detail

1. `artifact_session/readers.clj`:
   - New, Layer 0: `read-worktree-role-content` (host) and
     `read-capsule-role-content` (capsule, one command) return a role
     file's raw content, or nil when it is missing or empty. Each returns
     `::unread` when the read failed any other way (no permission on the
     file or on `.miniforge/`, or a directory at that path), and logs
     `:warn/role-file-unread`.
     `session-written-roles` returns the roles whose raw content differs
     between two reads, leaving out a role whose first read failed.
     `read-roles` maps roles to what a reader returns, and replaces
     `collect-worktree-artifacts`.
   - New, Layer 1: `role-content-reader-for-mode`, the raw counterpart of
     `role-reader-for-mode`.
   - `read-worktree-artifact` and `read-capsule-worktree-artifact` parse
     what the content readers return, so the comparison and the parse
     read the same bytes. `read-capsule-worktree-artifact` moves to
     Layer 1. Both parse nothing after a failed read. Parse warnings and
     paths are unchanged.
   - `artifact_session/parsing.clj`: the `:warn/role-file-unread` message.
2. `artifact_session.clj` `run-session`: reads the raw role files before
   calling `body-fn` and again after, and parses only the roles in
   `session-written-roles` of the two into `:worktree-artifacts`. The
   docstring says so. `:warn/no-artifact-found` fires when the session
   collects, has no MCP artifact and no parsed role artifact, and wrote no
   role file (`wrote-role-file?`), replacing `any-file-existed?`.
   `readers/any-worktree-files-exist?` is removed.
3. `artifact_session_test.clj`, `artifact_session_error_test.clj`,
   `artifact_session_capsule_test.clj`: the eleven tests that pre-wrote a
   role file now write it in the session body.
4. `artifact_session_error_test.clj`: new
   `with-session-leaves-out-an-earlier-sessions-role-file-test`. An
   `implement.edn` already on disk is not reported when the session writes
   nothing, including when its `created-at` does not parse, and is
   reported with its new content when the session rewrites it. A session
   that writes nothing logs the no-artifact WARN although that file is on
   disk. A
   directory at `.miniforge/implement.edn` does not stop the session: the
   body runs, the role is left out, and the failed read is logged. An
   unchanged `implement.edn` in a `.miniforge/` that cannot be searched
   until the session restores the permission is not reported, and the
   failed read is logged.
5. `artifact_session_capsule_test.clj`: new
   `capsule-role-file-with-unread-baseline-is-not-written-test`. The
   pre-session read of an existing `implement.edn` fails with
   `:exec-failed` and later reads succeed; the unchanged file is not
   reported, and the failed read is logged. New
   `capsule-role-file-in-unsearchable-dir-is-not-written-test` covers the
   same unsearchable `.miniforge/` case in capsule mode.
   `capsule-warn-fires-when-both-sources-absent-test` also checks that a
   missing role file is not logged as a failed read. The `local-cat-exec!`
   stub runs file reads in a local `sh -c` instead of parsing the path out
   of the command. The exec stubs in `artifact_session_test.clj`,
   `artifact_session_capsule_workdir_test.clj` and
   `claude_hook_settings_test.clj` return `:ok? true` and `:exit-code 0`
   under `:data`, as an executor does.
6. Stratum changes in the two test files, described in step 4 above. No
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
- A role file that cannot be read before the session is not reported
  even if the session writes it; the result falls through to the MCP
  artifact and the file fallback. A failed role-file read logs a WARN.
  Before this PR, a failed capsule read returned nothing, silently, and a
  failed host read threw after the session.
- A session that writes no role file and submits no MCP artifact logs
  `:warn/no-artifact-found` even when an earlier session's role file is on
  disk. Before, any role file on disk hid it. The INFO "MCP artifact not
  submitted" no longer fires for such a file either.
- In capsule mode, a role file the session wrote that fails to parse now
  logs only the parse WARN. Before, capsule mode did not check for files on
  disk, so it also logged `:warn/no-artifact-found`.

## What this does not change

- Role files are not deleted. The runtime only stops reporting an
  unchanged one as new output.
- An implementer session that delivers its work by editing files, with no
  MCP artifact and no role file, still logs `:warn/no-artifact-found`: the
  session layer does not see the file fallback, which the implementer
  collects afterwards. That is unchanged from main.

## Testing Plan

- New regression test fails without the source change (1 failure) and
  passes with it.
- The unparseable-`created-at` case fails against the first push's
  parsed comparison (1 failure) and passes with the raw one.
- The failed-baseline capsule test fails against the second push's reader
  (2 failures) and passes with this one.
- The directory case errors against the third push's reader
  (`FileNotFoundException`) and passes with this one.
- The no-artifact WARN assertion fails against the merge commit, which
  still used `any-file-existed?` (1 failure), and passes with the fix.
- The two unsearchable-`.miniforge/` tests fail against the fifth push's
  readers (4 failures: the earlier `implement.edn` is promoted and no
  failed read is logged) and pass with these. Both assert first that the
  directory hides the file, so they cannot pass vacuously when run as
  root.
- Full `agent` component suite, after merging main: 65 namespaces, 670
  tests, 3321 assertions, 0 failures.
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
- [x] Regression tests for failed pre-session reads (capsule and host)
- [x] Regression tests for a `.miniforge/` that cannot be searched (capsule and host)
- [x] Eleven tests updated to write role files inside the session
- [x] Pre-existing SL003 in the capsule test cleared
- [x] clj-kondo and stratum-lint clean
- [x] PR doc
