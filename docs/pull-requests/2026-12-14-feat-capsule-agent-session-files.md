<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent): a governed session's config goes in the executor's session files, not the checkout

## Overview

A step of the governed-mode fix (N11 §6.1, §6.2). A governed (capsule) artifact session wrote its MCP
config and Claude hook settings into `<capsule-workdir>/.miniforge-session/`, inside the checkout the agent
edits. The agent could rewrite its own hook, and `git add -A` in the checkout could stage the files.

Now the session writes both files through the executor's session-file writer
(`:execution/write-session-files-fn`, the executor's `write-session-files!`), which puts them on the
capsule's read-only session mount, and removes them when the session ends. The context server's writable
artifact directory moves to the capsule's `/tmp`, outside the checkout.

## Changes in Detail

1. `create-capsule-session!` takes a fifth argument, `{:write-session-files! :remove-session-files!}`, and
   gives each session a random `:session-id`. Its writable directory (`:dir`, the context server's
   `--artifact-dir`) is `/tmp/miniforge-artifacts-<session-id>` in the capsule.
2. `write-capsule-mcp-config!` writes `mcp-config.json` and `claude-settings.json` with the writer, under the
   session id, and points the CLI at the directory the writer returns (`:config-dir`, `:mcp-config-path`,
   the settings path). It no longer writes them with `cat` through the executor's shell.
3. The session does not start the agent CLI, and removes what it made, when:
   1. The context has no writer: `:artifact-session/session-files-fn-missing`.
   2. The writer fails or returns no directory: `:artifact-session/session-files-failed`, with the writer's
      message as the reason, or the whole result when it has no message (a nil `:message` included).
   3. The writer returns a directory in the checkout (the capsule workdir or under it, compared by path
      elements once both are normalized), or a relative one, which the CLI would resolve against the
      checkout: the same key, with `:artifact-session/session-files-in-checkout` as the reason.

   None of these throws (rule 005). `write-capsule-mcp-config!` puts a failed LLM response on the session
   as `:refusal`: `{:success false :error {:type "session-files-refused" :message m} :anomaly <:fault>}`,
   whose anomaly data holds `:component` and `:missing` or the writer's `:error`. `with-session` and
   `with-readonly-session` return it as `:llm-result` and do not call the body or read the session: no
   artifact, no worktree artifacts, context reads or answers (`:codex-answer-log :absent`); `with-session`
   also returns the pre-session snapshot and `:session-mode :capsule`. `readers/allowlist-refused?` reads
   this refusal as terminal, as it reads the Cursor allowlist refusal, so the implementer collects no files,
   and the reviewer (no enumeration retry) and curator treat it as a refusal. No caller runs a submission
   retry on it: `submission-retry?` and the planner's check need usable content, and the refusal has none.
   The planner, tester and releaser get it as a failed LLM result through `normalize-llm-result`.

   A writer that throws is an unexpected failure: the session is removed and the exception propagates.
4. `cleanup-capsule-session!` removes the writable directory, then the session files. The second step runs
   when the first throws an exception or is interrupted, not when it throws a JVM Error, which propagates at
   once. The OCI and Kubernetes transports answer an interrupt as data and set the thread's flag again; the
   flag is cleared after each step, so the second step's interruptible removal runs, and an interrupt during
   either is set again on the thread afterwards.
5. The hook's Bash deny list refuses a command naming `miniforge-artifacts-`, absolute or relative. The writable
  directory is
   outside the checkout, so the file tools already refuse it; the old `.miniforge-session/` Bash pattern kept
   the shell from writing `artifact.edn`, `answers.edn` or `context-reads.edn` there, and this one does the
   same for the new directory.
6. `governed-session-args` reads the session's arguments from the context in one place for `with-session`
   and `with-readonly-session`. The unused `with-capsule-artifact-session` macro is removed.

## Behavior Changes

1. A governed session needs `:execution/write-session-files-fn` in its context; without
   `:execution/remove-session-files-fn` it runs, and its session files stay until the capsule is released.
   No workflow supplies the writer yet, so a governed agent session now fails before it starts the agent
   CLI. Governed runs already refuse to start an agent CLI on the host (#2847), and the client that
   runs it in the capsule is not wired yet, so no governed run reached an agent CLI before this PR either.

## Known Limits

1. The hook and the context server still run `bb miniforge`, and bb reads `bb.edn` from the working
   directory, which is the agent-writable checkout. An agent that writes its own `bb.edn` there changes
   what the hook runs. The image contract PR moves both to a fixed path on the image's read-only root.
2. The workflow does not pass the executor's session-file functions yet. The governed client wiring PR
   puts them, with `:execution/execute-fn`, in the context.
3. The `.miniforge-session` entries stay in `tool-policy.edn` (protected paths, managed config paths, the
   Bash pattern, OpenCode's edit denies). After this PR miniforge writes nothing there and nothing loads it.
   A branch from a governed run before this PR can hold one, since the old directory was in the checkout,
   but nothing reads it either. They protect no path in use; they are removed in a follow-up, with the
   tool-policy test that uses the name, because this PR is at its size limit.
4. A deny pattern is defense in depth. A shell command can still reach the writable directory without
   naming it (a glob, a variable). The context server writes there as the same capsule user.
5. The session trusts the writer's directory once it is absolute and outside the checkout. That it is
   read-only to the agent rests on the executor's `write-session-files!` (the OCI session mount PR); these
   tests stub the writer.
6. A writer that throws still ends the session with that exception, after removing it, rather than with a
   refusal: no executor's writer throws on an expected failure, so a throw is a defect to surface.
7. When the writer put the files in the checkout and the context has no `:remove-session-files!`, the
   session is refused but the files stay in the checkout until the capsule is released, where `git add -A`
   would stage them. The executors' writers (the OCI session mount PR) write outside the checkout.

## Testing Plan

### New tests

`agent.capsule-session-files-test`, with `capsule-session-support` (session-file functions that record each
call and answer as the executors do):

1. A governed session writes both files once under its session id; the CLI's paths are in the directory
   the writer returned; the context server is `bb miniforge context-server --artifact-dir <dir>` with
   `<dir>` under `/tmp/miniforge-artifacts-`; nothing writes either file through the shell; both are
   removed afterwards.
2. No writer: a terminal refusal (`allowlist-refused?`) with the catalog message, a `:fault` anomaly with
   `:missing`, empty artifacts, no body, nothing read, and the session removed once. A writer that fails
   (also with a directory, or with a nil message), answers ok with no directory, or answers with a directory
   in the checkout (`/workspace/.cfg`, `/workspace`, `cfg`, `/./workspace//x`): the refusal with its reason
   and the writer's `:error` in the anomaly data, only the removal ran, that session's directory removed,
   and `with-readonly-session` returns only its three keys. A sibling of the checkout (`/workspace2/cfg`) is
   accepted and the body runs. A writer that throws: its exception, and the session removed.
3. On a real git checkout with a host stand-in for the capsule, `git add -A` after the session wrote its
   files and outputs stages nothing (`git status` exits 0 with no output; no global excludes file).
4. Cleanup whose directory removal throws still removes the session files, and an interrupt during that
   removal is set on the thread afterwards (the test first checks that no interrupt is set). A directory
   removal that sets the flag and answers with a failure: the file removal runs with the flag clear, and the
   flag is set afterwards. A directory removal that throws a JVM Error: it propagates and the file removal
   does not run. Cleanup with no failure and no interrupt leaves none set.
5. `tool-policy-test`: a Bash write to `/tmp/miniforge-artifacts-s-1/artifact.edn` is denied, and one to
   `miniforge-artifacts-s-1/artifact.edn` after `cd /tmp`.

### Updated tests

`artifact-session-capsule-test`, `artifact-session-test`, `artifact-session-interrupt-test` (removal of the
session files is interruptible, as a kubectl call is), `artifact-session-capsule-workdir-test`,
`claude-hook-settings-test` and the cli `capsule-mcp-command-test` pass the session-file functions and read
the files from the writer.

### Counts and mutants

These ran under babashka on the head after merging main (`3f74ffcc2`); CI runs the brick suite on the JVM.

1. agent brick suite: 74 of 74 namespaces, 721 tests, 3742 assertions passed, 0 failures, 1 error:
   `invoke-catch-rethrows-errors`, which constructs a `StackOverflowError` by reflection; babashka's
   native image has no reflection entry for it. This PR does not change that test or the code it covers.
2. The cli `capsule-mcp-command-test`: 2 tests, 5 assertions, 0 failures.
3. 29 mutants, each run against the tests that cover it, all killed:
   1. A failed write that still starts the CLI.
   2. A missing writer replaced by one that reports success.
   3. A failed write that leaves the session in place.
   4. Cleanup that does not remove the session files.
   5. The writable directory in the checkout.
   6. A writer that throws leaving the session in place.
   7. A write answered ok with no directory accepted.
   8. An interrupt during cleanup not set again.
   9. Cleanup that stops when the directory removal throws.
   10. A failed write that returns a directory accepted (`(:ok? written)` dropped).
   11. A directory in the checkout accepted.
   12. The `/tmp/miniforge-artifacts-` Bash pattern removed.
   13. Cleanup that always sets the interrupt.
   14. A relative directory accepted.
   15. The paths compared without normalizing (`/./workspace//x` accepted).
   16. The Bash pattern only for the absolute path.
   17. The missing-writer refusal without `:missing` in its anomaly data.
   18. The failed-write refusal without the writer's `:error`.
   19. `with-session` running the body despite a refusal.
   20. `with-readonly-session` running the body despite a refusal.
   21. A nil writer message taken as no refusal (`get-in` with a default).
   22. Cleanup keeping an interrupt the first step answered as data.
   23. `allowlist-refused?` not reading the session-file refusal.
   24. A refused session cleaned up twice.
   25. A refused session left in place.
   26. `with-readonly-session` returning the full `with-session` map on a refusal.
   27. A refused session that still reads its outputs.
   28. The checkout compared as a text prefix (`/workspace2/cfg` refused).
   29. Cleanup that runs the file removal before rethrowing a JVM Error.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 666 of 600 reportable lines. The lines past 600 are merge-gate fixes: rule 005 (the
session-file refusals are returned as a failed LLM result, not thrown, and both session runners short-circuit on them),
rule 211, Copilot's findings (a nil writer message, an interrupt answered as data during cleanup), and two tests a fresh
review found missing (a sibling of the checkout is accepted; a JVM Error skips the file removal). Splitting them off
would leave this PR throwing on an expected failure or its fixes untested.

## Deployment Plan

None. Governed mode is not the default, and governed sessions cannot start an agent CLI until the client
wiring PR lands.

## Related Issues/PRs

1. #2847: governed runs refuse a host CLI. #3045: capsule exec functions. The OCI session mount PR adds the
   executor's `write-session-files!` this PR calls; this PR does not depend on it to build.
2. Next: the governed client wiring (puts the executor functions in the context, runs the CLI in the
   capsule), then the image contract (a fixed-path miniforge command for the hook).

## Checklist

1. [x] Failures returned as data at the executor boundary; refusals with messages from the catalog.
2. [x] New catches use `try+`.
3. [x] No session config is written into the agent-writable checkout, and tested.
