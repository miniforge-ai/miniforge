<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a host session's context servers read its worktree

## Overview

A host session's context server read files from the source root, the
user's checkout, even when the session had its own worktree. Only Codex's
command-line server read the worktree (`codex-read-root`, #3212). Claude's
`mcp-config.json`, Codex's `.codex/config.toml` and Cursor's
`.cursor/mcp.json` now follow the same rule: with an explicit worktree,
the server reads the worktree; without one, the source root, as before.

## Motivation

1. The implementer's native read tools are disallowed, so it reads files
   only through `context_read`. On a local run its session works in the
   run's worktree, which holds the files earlier rounds wrote, while the
   server read the checkout. Any file the session's cache did not hold
   came back as the checkout's version, or not at all when the run had
   created it.
2. PR #3395 stops seeding truncated file bodies into the cache, so that
   `context_read` reads such a file whole. With the server reading the
   checkout, that whole file would be the checkout's version. This PR
   comes first so that the whole file is the worktree's.
3. Cursor's server had the same fault. Codex's two configs disagreed. The
   command line (`-c mcp_servers.context.*`) read the worktree, and the
   project file's `[mcp_servers.artifact]` block read the checkout. The
   two name different servers, so neither overrides the other. Per
   `codex-supervision`'s docstring, Codex skips an untrusted project's
   `.codex/config.toml`. Where it loads the file, the session had both
   servers, one per root. #3212 kept the other backends on the source
   root without giving a reason, in its doc or its code.
4. Search had the same fault, found by the dogfooding loop on main.
   `context_write` writes to the worktree, and `context_grep` searches the
   cache first, then falls back to ripgrep in the server's read root.
   With separate roots, a grep after a write matched the source root's
   copy, so it returned text the write had replaced. A grep of a
   directory skips the cache and ran ripgrep in the source root, so it
   missed the new text. #3412 (`context_edit`) lists this as a known
   limit that this branch fixes.

## Changes in Detail

1. Behavior change: on a local run, every host session with a worktree
   reads that worktree through `context_read`, `context_grep` and
   `context_glob`, for every role and backend: Claude, Codex (command
   line and project file) and Cursor. A session with no worktree still
   reads the source root.
2. `artifact_session.clj`:
   1. `codex-read-root` is now `context-read-root`, with its docstring
      naming every backend.
   2. `write-mcp-config!` builds one `read-cmd` from it. Claude's
      `mcp-config.json`, Codex's supervision args, `.codex/config.toml`
      and `.cursor/mcp.json` all use it.
   3. The source-root command `srv-cmd` had no other use there and is
      gone. The capsule writer's own `srv-cmd` is a different binding and
      is unchanged.
3. New `projects/miniforge/test/.../context_read_root_integration_test.clj`.
   An implementer and a reviewer session have a source root and worktree
   that hold different contents of one file. `context_read`, through the
   server each of the four configs starts, returns the worktree's
   contents. A session with no worktree reads the source root's. A second
   test writes through each server with `context_write`, then greps: no
   grep finds the replaced text, and a grep of the whole tree finds the
   new text. The Cursor CLI is not run: the tests read the written files.
   It is a project test because it uses the context-server base and
   starting a session takes over 100 ms.

## Testing Plan

1. The new tests and the session tests around them
   (`codex-session-integration-test`, `role-link-session-integration-test`,
   `artifact-session-test`, `artifact-session-extended-test`,
   `artifact-session-capsule-test`, `capsule-session-files-test`,
   `artifact-session-error-test`): 113 tests, 578 assertions, 0 failures.
   The new tests take 598 ms and 444 ms, which is why they are project tests.
2. Six mutants of `artifact_session.clj`, each killed:
   1. `context-read-root` always gives the source root.
   2. It always gives the workdir.
   3. Claude's config takes the source-root command's args.
   4. Codex's supervision args take the source-root command.
   5. `.codex/config.toml` takes the source-root command.
   6. `.cursor/mcp.json` takes the source-root command.

## Deployment Plan

No configuration or data change. The change takes effect on the next
local run. A project `.codex/config.toml` or `.cursor/mcp.json` that a
session writes is restored at cleanup, as before.

## Related Issues/PRs

1. #3212 gave Codex's command-line server the worktree read root.
2. #3395 (implementer context budget) stops caching truncated bodies and
   must merge after this PR; its doc notes the dependency.
3. #3412 (`context_edit`) names this branch for the grep limit, depends
   on this PR, and will merge main after it. With this PR's read root,
   that PR no longer needs its own handling of two checkouts. The two
   PRs' artifact session test files may conflict; that PR resolves the
   conflict on its side.

## Checklist

1. A host session with a worktree reads and greps the worktree through
   every backend's config; one without reads the source root.
2. Nothing in `write-mcp-config!` still builds the source-root command.
3. The new test file carries the Apache 2.0 header.
4. The new test is in `projects/miniforge/test`.
