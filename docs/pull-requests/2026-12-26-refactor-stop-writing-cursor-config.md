<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# refactor(agent): sessions stop writing Cursor's config files

**Branch:** `refactor/stop-writing-cursor-config`
**Base:** `refactor/remove-cursor-refusal`
**Depends On:** the PR for `refactor/remove-cursor-refusal`, and #3543

## Overview

A host session wrote `.cursor/mcp.json` and `.cursor/cli.json` into the task's
worktree at the start and put them back at the end, whichever backend ran. It no
longer touches either file. Third of four PRs.

## Motivation

PR #3543 removed the Cursor backend, so nothing Miniforge starts reads those files.

## Changes in Detail

| File | Change |
|------|--------|
| `artifact_session.clj` | `write-mcp-config!` writes one file in the worktree, `.codex/config.toml`, and `cleanup-session!` restores that one. |
| `cli_config.clj` | The deny rules for where links lead, and for the git dir a `.git` file names, are gone. |
| `tool-policy.edn` | A comment says why agents still may not write `.cursor/mcp.json` or `.cursor/cli.json`: the operator's own Cursor would load them. The rules are unchanged. |
| `artifact_session_link_test.clj` | The hard-link, symlink and moved-root checks used Cursor's files. They now use `.codex/config.toml`. |
| `role_link_session_integration_test.clj` | The same. |
| `context_read_root_integration_test.clj` | No longer reads the context server from `.cursor/mcp.json`. |

## Known limits

The functions that built the two files are still in `cli_config.clj`, with their own
tests. The next PR deletes them. They are apart so that each PR stays under the size
limit.

## Testing Plan

CI runs the suites on the JVM and under Babashka, and the integration tests.

## Deployment Plan

None. A project's own `.cursor` files are no longer rewritten during a run.

## Related Issues/PRs

1. #3543.
2. #2936.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests updated
