<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# refactor(agent): delete the functions that built Cursor's config files

**Branch:** `refactor/delete-cursor-config-builders`
**Base:** `refactor/stop-writing-cursor-config`
**Depends On:** the PRs for `refactor/stop-writing-cursor-config` and
`refactor/remove-cursor-refusal`, and #3543

## Overview

Deletes the functions that wrote and cleaned up `.cursor/mcp.json` and
`.cursor/cli.json`, with their tests. Last of four PRs. Miniforge now has no code
that runs Cursor or prepares a session for it.

## Motivation

The PR before this one removed the last calls to these functions.

## Changes in Detail

| File | Change |
|------|--------|
| `cli_config.clj` | The builders of Cursor's permission rules and MCP config, and their cleanup, are gone. |
| `artifact_session.clj` | Their five aliases are gone. |
| `artifact_session_cursor_deny_test.clj` | Deleted. |
| `artifact_session_test.clj`, `artifact_session_extended_test.clj` | The tests of those functions are gone. |

## What #2936 asked for

1. Cursor sessions must not allow `context_write` for roles that may not write. There
   are no Cursor sessions any more.
2. `context_write` must refuse agent config files. #3520 did that, and it stays.

## Kept

1. `.cursor/rules` and `.cursor/packs`, which Miniforge reads.
2. The refusal of agent writes to `.cursor/mcp.json` and `.cursor/cli.json`, in the
   tool policy, the context server and OpenCode's rules. The operator's own Cursor may
   load those files.
3. The control plane's `cursor` label for outside agents that register themselves.

## Testing Plan

CI runs the suites on the JVM and under Babashka. A search of `components`, `bases`
and `projects` finds `cursor` only in the kept items above, in the reason shown for the
removed backend, and in pagination cursors.

## Deployment Plan

None.

## Related Issues/PRs

1. Closes #2936.
2. #3543, #3520.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests removed with the code they covered
