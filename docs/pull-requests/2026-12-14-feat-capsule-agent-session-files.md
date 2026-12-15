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
3. The session refuses to start the agent CLI, and removes what it made, when:
   1. The context has no writer: `:artifact-session/session-files-fn-missing`.
   2. The writer fails or returns no directory: `:artifact-session/session-files-failed`, with the writer's
      reason.
   3. The writer throws: its exception.
4. `cleanup-capsule-session!` removes the writable directory, then the session files. Each step runs even
   if the other throws or is interrupted (a JVM Error still propagates); an interrupt during either is set
   again on the thread afterwards.
5. `governed-session-args` reads the session's arguments from the context in one place for `with-session`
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

## Testing Plan

### New tests

`agent.capsule-session-files-test`, with `capsule-session-support` (session-file functions that record each
call and answer as the executors do):

1. A governed session writes both files once under its session id; the CLI's paths are in the directory
   the writer returned; the context server is `bb miniforge context-server --artifact-dir <dir>` with
   `<dir>` under `/tmp/miniforge-artifacts-`; nothing writes either file through the shell; both are
   removed afterwards.
2. No writer: refused before the body, with the catalog message, and the session removed. A writer that
   fails, or answers ok with no directory: refused with its reason, only the removal ran, and that
   session's directory removed. A writer that throws: its exception, and the session removed.
3. On a real git checkout with a host stand-in for the capsule, `git add -A` after the session wrote its
   files and outputs stages nothing (`git status` exits 0 with no output; no global excludes file).
4. Cleanup whose directory removal throws still removes the session files, and an interrupt during that
   removal is set on the thread afterwards.

### Updated tests

`artifact-session-capsule-test`, `artifact-session-test`, `artifact-session-interrupt-test` (removal of the
session files is interruptible, as a kubectl call is), `artifact-session-capsule-workdir-test`,
`claude-hook-settings-test` and the cli `capsule-mcp-command-test` pass the session-file functions and read
the files from the writer.

### Counts and mutants

These ran under babashka, since the shared JVM slots were busy; CI runs the brick suite on the JVM.

1. agent brick suite: 705 tests, 3530 assertions passed, 0 failures, 1 error:
   `invoke-catch-rethrows-errors`, which constructs a `StackOverflowError` by reflection; babashka's
   native image has no reflection entry for it. This PR does not change that test or the code it covers.
2. The changed and new test namespaces, with the cli `capsule-mcp-command-test`: 71 tests, 318 assertions, 0 failures.
3. 9 mutants of `artifact-session`, each run against those namespaces, all killed:
   1. A failed write that still starts the CLI.
   2. A missing writer replaced by one that reports success.
   3. A failed write that leaves the session in place.
   4. Cleanup that does not remove the session files.
   5. The writable directory in the checkout.
   6. A writer that throws leaving the session in place.
   7. A write answered ok with no directory accepted.
   8. An interrupt during cleanup not set again.
   9. Cleanup that stops when the directory removal throws.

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
