<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Codex sessions get no context_write

## Overview

A Codex session no longer gets the context server's `context_write` tool. That tool
writes outside Codex's sandbox, and no hook checks the paths a Codex call names. Codex
writes files by patch, inside its sandbox, instead.

## Motivation

PR 3212 gave each Codex session its role's context tools, `context_write` among them for
every role that writes, with each call approved. The context server is a separate process
that Codex starts, so its writes are outside Codex's sandbox. `handle-context-write`
refuses only absolute paths and `..` escapes. A Claude session's `context_write` call goes
through miniforge's PreToolUse hook, which refuses `.git` and the protected and managed
config paths. Codex runs no such hook. A Codex session could therefore write into `.git`,
such as a hook script the host's git later runs, or into a path the policy protects.

## Changes in Detail

1. `tool_policy.clj`: `codex-withheld-context-tools` names `context_write`, and
   `codex-grants` leaves it out of `:context-tools`. Every role keeps its read tools and
   its `:write` ability, which gives Codex its patch tool in a `workspace-write` sandbox.
   The context server's name for a tool is now `context-tool`, a named function.
2. The tool policy test and the Codex session test expect no `context_write` for any role.
3. `prompts/implementer.edn` no longer says `context_write` works on Codex. Its delivery
   steps, turn budget and submission steps tell a Codex implementer to write with its
   patch tool, and keep the `Write` and `Bash` fallback for the other backends.

## Testing Plan

1. `tool_policy_test`: every role's Codex context tools are the read tools alone.
2. `codex_session_integration_test`, host and capsule: the implementer still gets a
   `workspace-write` sandbox and `context_read`, and no `context_write`.
3. The component tests of llm, agent-worker and agent, on the JVM.

## Known Limits

1. The context server still checks no protected paths itself. Giving Codex
   `context_write` back needs that check in `handle-context-write`, which this PR does
   not add.
2. Inside the worktree, Codex's own writes are bounded by its sandbox, not by miniforge's
   protected-path policy. PR 3212's Known Limits already note that Codex runs no such check.

## Related Issues/PRs

1. #3212: gave Codex its role's context tools.

## Checklist

- [x] Added or updated tests.
- [x] No change for Claude, Cursor or OpenCode sessions.
