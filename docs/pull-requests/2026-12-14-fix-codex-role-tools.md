<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Codex sessions keep to their role's tools

## Overview

A Codex session now gets its role's tools and nothing else. The reviewer cannot write
or run a command. It also gets miniforge's context server, which Codex never loaded
before. Closes [issue 2969](https://github.com/miniforge-ai/miniforge/issues/2969).

## Motivation

1. Every Codex call ran with a writable workspace, a shell, web search and sub-agents,
   whatever its role. Claude, OpenCode and Cursor sessions are each held to their role.
2. Miniforge wrote its context server into the worktree's `.codex/config.toml`. Codex
   prints "Untrusted project-local configuration is disabled" and skips that file. None
   of the 61 Codex sessions logged on this machine in December called a context tool. All
   their reads went through the shell.
3. So the shell could not be taken from a role alone: the role could then read nothing.

## Changes in Detail

1. `tool-policy.edn`: `:codex/abilities` says what each tool gives a Codex session: a
   shell, writing, reading images, web search or sub-agents.
2. `tool_policy.clj`, `tool_supervisor.clj`: `codex-grants` turns a role into its
   abilities and the context tools it may call. A role the policy does not list gets
   neither.
3. `artifact_session.clj`, `cli_config.clj`: host and capsule sessions pass those grants
   on, with the command that starts the context server.
   1. A host session with its own worktree starts Codex's server reading that worktree.
      The other backends' servers still read the source root. A Codex reviewer reads
      only through its server, so the source root would show it the code before the
      work.
4. `cli_args.clj`, `codex-args`:
   1. The sandbox is `workspace-write` only for a call that may write, else `read-only`.
   2. Each missing ability is turned off by its own switch.
   3. The context server goes on the command line, offering only the role's tools. It is
      required, so a session whose server cannot start ends at once with an error.
   4. A call outside a session gets nothing. The other backends already did that.
   5. Image generation is its own switch, and no tool grants it. Codex turns it on by
      default, and turning off image viewing leaves it on. Its tool sends the image files
      the model names to the provider, and writes the images it makes to disk.
   6. Apps are their own switch too, and no tool grants them. Codex turns them on by
      default and adds a hosted MCP server whose tools reach the apps connected to a
      ChatGPT sign-in.
5. The native Codex worker builds its launch from the same function, so it now names what
   it wants:
   1. Without a gateway it keeps every ability, as its environment confines it.
   2. The governed profile names a shell and writing. It turned sub-agents off with
      `--disable multi_agent`, which has no effect for `gpt-5.6-luna`. They are now off.
      Its own `--disable apps` is gone: that switch now comes from the shared function.

### Decisions

1. The server goes on the command line because trusting the project would also load the
   repository's own Codex settings, hooks and servers.
2. No role is refused Codex. Every tool that a role drops can be turned off.

## Testing Plan

1. The real Codex 0.177.3 CLI ran against a fake model on this machine, with the
   arguments of each role's session. The model tried a command, a patch, a context read
   and a context write:

   | Session | Command | Patch | Context read | Context write |
   | --- | --- | --- | --- | --- |
   | Planner, releaser | no such tool | written | answered | written |
   | Implementer, tester | ran | written | answered | written |
   | Reviewer | no such tool | refused | answered | no such tool |
   | No role, or no session | no such tool | refused | no such tool | no such tool |

2. The context server in those runs was miniforge's own.
3. The agent, llm and native worker tests that cover this pass: 156 tests, 888
   assertions. The session test takes over 100 ms, so it is in the miniforge
   project's integration tests.
4. 22 deliberate faults were tried one at a time, and the tests caught each one.
5. The governed worker's own switches left `spawn_agent` in place for `gpt-5.6-luna`.
   With the new one it is gone.
6. A host session whose source root and worktree hold different copies of a file: Codex's
   server reads the worktree's copy. With the source root as its read root, the test
   fails.
7. Image generation: Codex 0.177.3 lists `image_generation` as on by default. Its tool
   gate returns false first when the feature is off. The installed 0.179.0 accepts
   `--disable image_generation`; it exits on a feature it does not know.
8. Apps: Codex 0.177.3 lists `apps` as on by default, and its MCP extension removes the
   hosted `codex_apps` server when the feature is off. The installed 0.179.0 accepts
   `--disable apps`.

## Known Limits

1. Claude's hook also checks each command and path against the policy. Codex has no such
   check: the implementer and the tester can run any command that the sandbox allows.
2. With a shell, those two can still read files past the context cache.
3. The image tool and the apps were not run. Codex offers them only through a ChatGPT
   sign-in, the image tool only on a paid plan, and the fake model's provider has none.
4. Miniforge still writes `.codex/config.toml`, which Codex still skips. Removing that
   touches files that PR 3033 changes, so it follows separately.

## Related Issues/PRs

1. [PR 3038](https://github.com/miniforge-ai/miniforge/pull/3038) fixes the system prompt
   of every Codex call. Its one line is also here.

## Checklist

- [x] Tests added.
- [x] Checked against the real CLI.
- [x] Updated `docs/configuration.md`.
