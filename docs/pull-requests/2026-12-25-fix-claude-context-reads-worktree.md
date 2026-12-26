<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a host Claude session reads its worktree through the context server

## Overview

A host session's Claude context server read files from the source root,
the user's checkout, even when the session had its own worktree. A host
Codex session already read the worktree (`codex-read-root`, #3212). Claude
now follows the same rule: with an explicit worktree, its context server
reads the worktree; without one, the source root, as before.

## Motivation

The implementer's native read tools are disallowed, so it reads files only
through `context_read`. On a local run its session works in the run's
worktree, which holds the files earlier rounds wrote, while the server
read the checkout. Any file the session's cache did not hold came back as
the checkout's version, or not at all when the run had created it.

PR #3395 stops seeding truncated file bodies into the cache, so that
`context_read` reads such a file whole. With the server reading the
checkout, that whole file would be the checkout's version. This PR comes
first so that the whole file is the worktree's.

## Changes in Detail

1. Behavior change: on a local run, every Claude role, the planner and
   the reviewer included, now reads the run's worktree through
   `context_read`, `context_grep` and `context_glob`, not the user's
   checkout. A session with no worktree still reads the source root.
2. `artifact_session.clj`:
   1. `codex-read-root` is now `context-read-root`, with its docstring
      naming both uses.
   2. `write-mcp-config!` builds one `read-cmd` from it. Claude's
      `mcp-config.json` and Codex's supervision args both use it.
   3. The project `.codex/config.toml` and Cursor's `.cursor/mcp.json`
      still carry the source-root command, unchanged.
3. New `projects/miniforge/test/.../claude_session_integration_test.clj`:
   for an implementer and a reviewer session whose source root and
   worktree hold different contents of one file, `context_read` through
   the server Claude's config starts returns the worktree's. A session
   with no worktree reads the source root's. It is a project test because
   it uses the context-server base and starting a session takes over
   100 ms.

## Testing Plan

1. The new test and the session tests around it
   (`codex-session-integration-test`, `role-link-session-integration-test`,
   `artifact-session-test`, `artifact-session-extended-test`,
   `artifact-session-capsule-test`, `capsule-session-files-test`,
   `artifact-session-error-test`): 112 tests, 577 assertions, 0 failures.
   The new test takes 402 ms, which is why it is a project test.
2. Three mutants of `artifact_session.clj`, each killed:
   1. `context-read-root` always gives the source root.
   2. It always gives the workdir.
   3. Claude's config takes the source-root command's args again. (The
      same swap of the command alone is equivalent: both commands are
      `bb`.)

## Deployment Plan

No configuration or data change. The change takes effect on the next
local run.

## Related Issues/PRs

1. #3212 gave Codex the worktree read root.
2. #3395 (implementer context budget) stops caching truncated bodies and
   must merge after this PR; its doc notes the dependency.

## Checklist

1. A host Claude session with a worktree reads the worktree; one without
   reads the source root.
2. Codex's read root is unchanged.
3. The new test file carries the Apache 2.0 header.
4. The new test is in `projects/miniforge/test`.
