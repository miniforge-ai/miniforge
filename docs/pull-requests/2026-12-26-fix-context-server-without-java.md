<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the context server starts without Java

**Branch:** `fix/context-server-without-java`
**Base:** `main`

## Overview

Agents get miniforge's context tools (`context_read`, `context_edit` and the rest)
from a server that their CLI starts. In a fresh checkout that start needed Java, and
when Java was slow or refused, the agent ran without those tools. The server now
starts from a config of its own that needs no Java.

## Motivation

The server ran as a task of the workspace's `bb.edn`. That file has dependencies on
other directories of the workspace, and the task added one more. Babashka caches such
a dependency by its full path, so the first start of the server in each new checkout
resolves them again. Babashka before 1.13.221 runs Java for that, and `:min-bb-version`
is 1.12.215. Later versions do it themselves unless `BABASHKA_DEPS_RESOLVER` is `jvm`.

The CLI allows the server 30 seconds. On a host where Java commands queue, the
setting that lets them wait did not reach the server, so `java` was refused and the
server ended within a second. The last three dogfood runs had no context tools for
this reason. Only the agent CLI's own output showed the server as `failed`.

The lint gate's commands had the same fault, which #3419 fixed.

## Changes in Detail

| File | Change |
|------|--------|
| `bases/mcp-context-server/bb.edn` | New. The server's source paths and its task, with no dependencies. |
| `bb.edn` | The `mcp-context-server` task moves out. |
| `agent/artifact_session/own_checkout.clj` | New. The lookup of miniforge's own checkout, moved from `cli_config.clj`. It now asks for the server's config where it asked for the task. |
| `agent/artifact_session/cli_config.clj` | The server command uses the new config. |
| `context_server_start_integration_test.clj` | Starts the real command with nothing resolved and a `java` that fails. |
| `artifact_session_command_test.clj` | The command's new form, and a checkout without the config. |

The task's one extra dependency was cheshire, which Babashka has built in.

## Known limits

1. A run still says nothing when the CLI reports the server as failed. That needs its
   own change.
2. `bb mcp-context-server` from the workspace root no longer exists. Nothing in the
   repository called it but the command changed here.

## Testing Plan

1. The new integration test passes, and fails when the config gets one of the
   workspace's dependencies back. That was checked with Babashka 1.12.217. The test
   sets `BABASHKA_DEPS_RESOLVER` to `jvm`, so later versions should fail the same way.
2. The session, command, Codex and capsule tests around it pass under Babashka: 82
   tests, 397 assertions. CI runs them on the JVM.
3. By hand, in a copy of the checkout at a new path with Java blocked: the old command
   ends with an error, and the new one lists its tools.

## Deployment Plan

None.

## Related Issues/PRs

1. #3419 did the same for the lint gate's commands.
2. #3412 added `context_edit`, which the affected runs could not use.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added, and seen to fail without the fix
