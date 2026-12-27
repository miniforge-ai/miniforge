<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# refactor(agent): drop the checks that decided whether Cursor may run

**Branch:** `refactor/remove-cursor-refusal`
**Base:** `refactor/remove-cursor-backend`
**Depends On:** #3543

## Overview

Before each LLM call, every role asked `cursor-allowlist-refusal` whether Cursor's
permission file was in place. #3543 removed the backend, so no client can have it and
the check always answered "go on". This PR deletes the check and its callers. Second
of four PRs.

## Motivation

The check is dead code once the backend is gone. It also ran git and rewrote
`.cursor/cli.json` before every call, for every backend.

## Changes in Detail

| File | Change |
|------|--------|
| `artifact_session.clj` | `cursor-allowlist-refusal`, the per-role rewrite of `.cursor/cli.json`, `launch-dir` and the six refusal messages are gone. |
| `artifact_session.clj` | `run-session` no longer looks for a refusal. A governed session that is refused returns before `run-session` starts, so only Cursor's refusal could reach it. |
| `readers.clj` | `allowlist-refused?` is now `session-refused?`. It still marks a governed session whose session files cannot be written, and the implementer, reviewer and curator still treat that as final. |
| Role sessions, retries, curator | They call the LLM directly. The options they pass are the same. |
| `releaser_test.clj` | Checks that the releaser's LLM call disallows `Bash`, not what Cursor's file said about it. |
| `artifact_session_link_test.clj` | Checks that each role passes its worktree and disallowed tools to the LLM call. |
| `reviewer_test.clj` | The split-review test now refuses the second session itself. |
| `work/` | The multi-backend parity spec, its theme and the queue no longer ask for a Cursor adapter. |
| `mcp-context-server` | Two docstrings no longer name Cursor. The server still refuses writes to agent config files. |

## Known limits

A session still writes and restores `.cursor/mcp.json` and `.cursor/cli.json`. The
next two PRs remove that.

## Testing Plan

CI runs the suites on the JVM and under Babashka.

## Deployment Plan

None. Runs on the other backends make the same LLM calls.

## Related Issues/PRs

1. Depends on #3543.
2. #2936.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added
