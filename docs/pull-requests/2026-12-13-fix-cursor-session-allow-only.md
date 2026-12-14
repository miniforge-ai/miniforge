<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a Cursor session's allowlist holds only the role's rules

## Overview

A host session writes Cursor's `.cursor/cli.json` allowlist into its config root, which is the task worktree when
the session has one. The writer kept every `allow` rule the project's file already held and added the role's rules
to them. A role's restrictions are expressed by omission: the reviewer drops `Write(**)`, and no role gets `Shell(*)` or
`Read(**)`, since shell and native reads have no rule in any role's set. So a repository that commits a
`.cursor/cli.json` allowing `Shell(*)` or `Write(**)` gave those tools to every role, the reviewer included, and
Cursor runs with `--force`. The session allowlist now holds only the role's allow rules,
plus the project's deny rules and the managed denies. Cleanup still puts the project's exact bytes back.

Based on main. Not part of the PR #2263 stack.

## Motivation

A push security review found the gap on main in `cli-config/write-cursor-permissions!`. Keeping the project's
allow rules bought nothing during the session: the session keeps the file's pre-session bytes in memory
(`:mcp-config-restore`) and cleanup restores them, so the project's rules come back either way.

## Changes in Detail

1. `write-cursor-permissions!` sets `permissions.allow` to `cursor-permission-allow` of the role's tools and
   disallowed tools, and nothing else. The project's `deny` rules stay, followed by `cursor-permission-deny`. The
   rest of the project's file is kept as before.
2. The backup and restore are unchanged.

## Other backends

1. Codex: `write-codex-mcp-config!` keeps a project's `.codex/config.toml` content and appends the `artifact`
   block, so a repository's own keys (another MCP server, `notify`, `sandbox_workspace_write.writable_roots` or
   `network_access`) would sit in the session's file. The config root can be the task worktree. Codex runs with
   `--ignore-user-config`, `--sandbox=workspace-write` and `-c approval_policy=never`, and it disables a project's
   `.codex/config.toml` unless the project is trusted, which `--ignore-user-config` leaves no record of
   (`docs/configuration.md`, and the 2026-11-04 Codex network-access PR doc, from Codex's source at `c90354172c5c`).
   So the repository's keys are not loaded, and this PR does not change the Codex writer. By the same reading, Codex
   also ignores the `artifact` block miniforge writes there. Neither was checked by running Codex. If a later Codex
   loads an
   untrusted project's config, the same fix applies there: the session file holds only the `artifact` block.
2. OpenCode: every call runs `--pure` (`cli-args/opencode-args`) with an inline config and
   `OPENCODE_DISABLE_PROJECT_CONFIG=1` (`cli-args/opencode-env`), so the worktree's project config is not read.
3. Claude: the session passes its own settings file and MCP config on the command line, and the project's
   `.claude/` settings are not loaded (`--setting-sources ""`).
4. Cursor's `.cursor/mcp.json`: `write-cursor-mcp-config!` keeps a project's other MCP servers next to `artifact`.
   Whether Cursor in print mode starts servers that were never approved was not checked against Cursor; miniforge
   does not pass `--approve-mcps`. Issue #2935 tracks it.

## Testing Plan

1. `artifact-session-test/session-allow-list-is-the-roles-only-test` runs a real session on a directory whose
   `.cursor/cli.json` allows `Shell(*)`, `Write(**)` and `Read(**)` and denies `Shell(rm)`. After disallowed tools
   that block writes (`Write`, `Edit`, `MultiEdit`, as the reviewer's do) are applied, the session file's allow list
   equals the role's rules, none of the project's
   allows is in it, and its deny list is the project's deny plus the managed denies. After `cleanup-session!` the
      file holds the project's exact bytes. It also checks the session's first write, which applies no role's
   disallowed tools and is the only write a releaser session gets: its allow list is the full managed set and none
   of the project's allows.
2. Every agent test namespace: 657 tests, 3207 assertions, 0 failures.
3. Mutation check: 2 mutants, both killed: the project's allow rules carried into the session file again (U1), or
   kept only on a write with no disallowed tools (U2).

## Deployment Plan

No migration. A project that relied on its own `.cursor/cli.json` allow rules inside a miniforge session no longer
gets them there; it keeps them outside sessions.

## Security Considerations

A role run under Cursor gets only the tools its role allows, whatever the repository's `.cursor/cli.json` says.

## Known Limits

1. Issue #2935: a project's other servers in `.cursor/mcp.json` stay in the session's file.
2. Issue #2936: every role's Cursor allowlist keeps `Mcp(context:context_write)`, the reviewer's included, and
   `context_write` can write any worktree file, `.cursor/cli.json` among them.
3. A Cursor call that starts outside the session's config root reads another directory's `.cursor/cli.json`,
   which this fix never touches: the tester and the releaser pass no `:workdir`, and a session without a worktree
   writes its allowlist in its temporary directory. PR #2837 (merged) refuses those calls, and PR #2932 starts the
   tester in the worktree. LLM calls made outside an agent session, such as the policy-pack semantic
   judge's, never install or check an allowlist (issue #2937).
4. The rest of the project's `.cursor/cli.json` (keys other than `permissions.allow` and `permissions.deny`) stays
   in the session's file, as before. No such key widens what Cursor does. The checked source is the config schema
   bundled in the installed Cursor CLI, version 2026.01.23-916f423; Cursor's CLI documentation pages now redirect
   elsewhere. The CLI merges each project `.cursor/cli.json` against a strict schema that holds only `permissions`
   (`allow` and `deny`). Keys that change what Cursor does without asking, such as `approvalMode` (`unrestricted`),
   `sandbox` (`mode`, `networkAccess`, `networkAllowlist`) and `webFetchDomainAllowlist`, are in the schema of the
   user's `~/.cursor/cli-config.json` only. A project file that holds one fails validation and is not merged. A later
   CLI version that accepts such a key from a project file would get it through the session's file.

## Related Issues/PRs

1. Issue #2935, Cursor's `.cursor/mcp.json` in a session.
2. Issue #2936, `context_write` in every role's Cursor allowlist.
3. PRs #2837 and #2932: Cursor runs only where the session installed its allowlist. Issue #2937: calls outside an
   agent session.
4. PR #2824 (merged): the in-memory restore of the project's config files.
