<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# refactor(llm)!: remove the Cursor backend

**Branch:** `refactor/remove-cursor-backend`
**Base:** `main`

## Overview

Miniforge no longer runs Cursor's CLI. Naming `cursor` as the backend, in a config,
a spec, `MINIFORGE_LLM_BACKEND` or `--backend`, now stops with the reason and the
backends to use instead. First of four PRs. This one makes Cursor impossible to
start. The next three delete the code that prepared its sessions.

## Motivation

Miniforge holds each role to a tool policy. On this backend it could not.

- The adapter ran the CLI with `--force`, which approves every tool call.
- Only the deny rules in `.cursor/cli.json` then restrict it. They match text in a
  path, so they cannot hold Cursor's file tools to the task's worktree, and the
  readme listed that as a known limit.
- The adapter had no hook in which Miniforge could check a call, as it has for Claude
  Code.

A later adapter, for Cursor or another CLI, has to meet that bar: it must enforce each
role's tool policy on its CLI.

## What someone with Cursor configured sees

`mf run`:

> Miniforge no longer supports the Cursor backend, because it cannot enforce its tool
> controls on Cursor's CLI. Known backends: anthropic-api, claude, codex, … Set one
> with `mf config backend <name>` or --backend.

`mf config set llm.backend cursor`, `mf config backend cursor`, `mf config validate`
and `mf doctor` give the same reason. No config file is changed.

## Changes in Detail

| File | Change |
|------|--------|
| `llm/backends.edn`, `backend_registry.clj`, `cli_args.clj` | The `:cursor` entry and its argument builder are gone. |
| `backend_registry.clj`, `llm/interface.clj` | `removed-backends` maps a removed backend to its reason. `create-client` answers with it, where an unknown backend still says "Unknown backend". |
| `client-defaults.edn` | `CURSOR_API_KEY` no longer reaches an agent CLI's environment. |
| `cli/config`, `cli/backends`, `doctor/checks`, `workflow_runner/context` | Each shows the reason in place of its "unknown backend" text. |
| `readme.md`, `docs/`, `specs/informative/` | Cursor is off the lists of backends and known limits. |
| Agent tests | The tests that start a Cursor client are gone. |
| `session_refusal_terminal_test.clj` | Was `cursor_refusal_terminal_test.clj`. The same checks now run on the refusal that stays: a governed session whose session files cannot be written. |

## Kept

1. `.cursor/rules`, the default folder Miniforge reads its own rules from, and
   `.cursor/packs`.
2. The refusal of agent writes to `.cursor/mcp.json` and `.cursor/cli.json`. The
   operator's own Cursor may load those files.
3. The control plane's `cursor` label. It names any outside agent that registers
   itself, and Miniforge does not start those.

## Known limits

Until the next PRs merge, a session still writes and restores `.cursor/mcp.json` and
`.cursor/cli.json`, and each role still asks `cursor-allowlist-refusal`, which now
always lets the call go on, since no client can have the Cursor backend.

## Testing Plan

1. `create-client`, `mf run`, `config set`, `config backend`, `config validate` and
   `doctor` each have a test for the removed backend.
2. CI runs the suites on the JVM and under Babashka.

## Deployment Plan

A breaking change for anyone who runs Miniforge through Cursor. They set another
backend. Merging to `main` releases it.

## Related Issues/PRs

1. #2936, which the last of the four PRs closes.
2. #3520, which extended the protection of agent config files.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added
