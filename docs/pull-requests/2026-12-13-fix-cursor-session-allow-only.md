<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a Cursor session denies the tools its role drops

## Overview

A host session writes Cursor's `.cursor/cli.json` into its config root, which is the task worktree when the session
has one. miniforge treated that file's `allow` list as default-deny: a role's restrictions were tools left out of
it. Cursor runs with `--force` (`cli-args/cursor-args`), and under `--force` the CLI approves every tool call that no
`deny` rule blocks, so leaving a tool out restricted nothing. On main, no Cursor role has been restricted by the
allowlist: the reviewer could run shell commands and write files, and every role could use native reads. The
session file now denies each native tool the role drops that Cursor has a rule for: `Write(**)` for `Write`, `Edit`
or `MultiEdit`, `Shell(*)` for `Bash` and `Read(**)` for `Read`. The managed denies and the project's denies stay.

The PR also fixes two gaps in the same file. The writer kept every `allow` rule the project's file held, so a
repository allowing `Shell(*)` or `Write(**)` passed them on; the allow list is now the role's set only. And the
session file now holds no key but `permissions`. Cleanup still puts the project's exact bytes back.

Based on main. Not part of the PR #2263 stack.

## Motivation

A push security review found the project-allow gap in `cli-config/write-cursor-permissions!`. Copilot's review of
this PR found that the allowlist restricts nothing under `--force`; the Cursor CLI bundle confirms it (Known Limit
4).

## Changes in Detail

1. `mcp-tool->cursor-permission`, the mapping `cursor-permission-allow` uses, also maps `:Bash` to `Shell(*)` and
   `:Read` to `Read(**)`. `mcp-tools` holds neither, so the allow list does not change.
2. `cursor-permission-role-deny` maps a role's `disallowed-tools` through that mapping. `write-cursor-permissions!`
   writes `deny` as the project's denies, then the role's, then `cursor-permission-deny`. Roles that call
   `cursor-allowlist-refusal` get: reviewer `Read(**)`, `Shell(*)` and `Write(**)`; planner `Read(**)` and
   `Shell(*)`; implementer and tester `Read(**)`. A rewrite keeps the denies already in the file, so they only grow
   within a session.
3. `permissions.allow` is `cursor-permission-allow` of the role's tools and disallowed tools, and nothing else.
4. The session file holds `permissions`, with only `allow` and `deny`, and no other key. The Cursor CLI accepts no
   other key from a project file and exits when it finds one (Known Limit 5), so a project key such as
   `approvalMode` would have stopped every Cursor call in the session. A project file whose top level is not a JSON
   object used to make the writer throw; the session now writes a valid file over it, and cleanup restores it.
5. Docstrings that called the allowlist default-deny now say what `--force` does: `cli-args/cursor-args`,
   `cursor-permission-allow`, `write-cursor-permissions!` and `write-mcp-config!`. The tester's and planner's
   comments say the disallow list becomes deny rules.
6. The backup and restore are unchanged.

## Other backends

1. Codex: `write-codex-mcp-config!` keeps a project's `.codex/config.toml` content and appends the `artifact`
   block, so a repository's own keys (another MCP server, `notify`, `sandbox_workspace_write.writable_roots` or
   `network_access`) would sit in the session's file. The config root can be the task worktree. Codex runs with
   `--ignore-user-config`, `--sandbox=workspace-write` and `-c approval_policy=never`, and it disables a project's
   `.codex/config.toml` unless the project is trusted, which `--ignore-user-config` leaves no record of
   (`docs/configuration.md`, and the 2026-11-04 Codex network-access PR doc, from Codex's source at `c90354172c5c`).
   So the repository's keys are not loaded, and this PR does not change the Codex writer. By the same reading, Codex
   also ignores the `artifact` block miniforge writes there. Neither was checked by running Codex. If a later Codex
   loads an untrusted project's config, the same fix applies there: the session file holds only the `artifact` block.
2. OpenCode: every call runs `--pure` (`cli-args/opencode-args`) with an inline config and
   `OPENCODE_DISABLE_PROJECT_CONFIG=1` (`cli-args/opencode-env`), so the worktree's project config is not read.
3. Claude: the session passes its own settings file and MCP config on the command line, and the project's
   `.claude/` settings are not loaded (`--setting-sources ""`).
4. Cursor's `.cursor/mcp.json`: `write-cursor-mcp-config!` keeps a project's other MCP servers next to `artifact`.
   Whether Cursor in print mode starts servers that were never approved was not checked against Cursor; miniforge
   does not pass `--approve-mcps`. Issue #2935 tracks it.

## Testing Plan

1. `artifact-session-test/write-cursor-permissions-role-deny-test`: a reviewer-shaped role's file denies
   `Shell(*)`, `Read(**)` and `Write(**)` beside the managed denies. A role with no disallowed tools (`nil` or `[]`)
   and a role that drops only tools with no Cursor rule (`Grep`, `Glob`, `LS`, `Agent`, `WebSearch`, `WebFetch`)
   get the managed denies only.
2. `artifact-session-test/session-allow-list-is-the-roles-only-test` runs a real session on a directory whose
   `.cursor/cli.json` allows `Shell(*)`, `Write(**)` and `Read(**)`, denies `Shell(rm)`, has a `comment` key in
   `permissions` and sets `approvalMode` to `unrestricted`. The session's first write, which applies no role's
   disallowed tools, has the managed allow set with no project allow carried in, and `permissions` is its only key.
   After disallowed tools that block writes (`Write`, `Edit`, `MultiEdit`) are applied, the allow list equals the
   role's rules, the deny list is `Shell(rm)`, `Write(**)` and the managed denies, `permissions` is the only key and
   holds only `allow` and `deny`. After `cleanup-session!` the file holds the project's exact bytes.
3. Every agent test namespace: 658 tests, 3214 assertions, 0 failures.
4. Mutation check: 6 mutants, all killed. The role's deny rules dropped (R1) or derived from the allowed set (R2);
   the project's allow rules carried into the session file again (U1) or kept only on a write with no disallowed
   tools (U2); the project's other keys kept in the session file (U3) or inside `permissions` (U4).

## Deployment Plan

No migration. Cursor roles now lose the tools their role drops, as Claude roles already do with
`--disallowedTools`: the reviewer can no longer run shell commands or write files natively (Known Limits 2 and 4
cover what remains), and every role that drops `Read`
reads through the MCP context tools (`context_read`, `context_grep`, `context_glob`). A Cursor run that relied on
native reads or shell under one of those roles will behave differently. A project that relied on its own
`.cursor/cli.json` allow rules inside a miniforge session no longer gets them there; it keeps them outside sessions.

## Security Considerations

Under `--force` the deny list is the only restriction the session file places on Cursor. A role run under Cursor
can no longer use a native tool its role drops when Cursor has a rule for it, whatever the repository's
`.cursor/cli.json` says. Known Limit 4 lists what the deny rules do not cover.

## Known Limits

1. Issue #2935: a project's other servers in `.cursor/mcp.json` stay in the session's file. If Cursor starts them,
   their tools are approved under `--force` unless denied.
2. Issue #2936: every role's Cursor allowlist keeps `Mcp(context:context_write)`, the reviewer's included, and
   `context_write` can write any worktree file, `.cursor/cli.json` among them.
3. A Cursor call that starts outside the session's config root reads another directory's `.cursor/cli.json`,
   which this fix never touches: the tester and the releaser pass no `:workdir`, and a session without a worktree
   writes its file in its temporary directory. PR #2837 (merged) refuses those calls, and PR #2932 starts the
   tester in the worktree. LLM calls made outside an agent session, such as the policy-pack semantic judge's,
   never install or check the file (issue #2937).
4. What `--force` does was read from the Cursor CLI bundle installed here, version 2026.01.23-916f423, not checked
   live: running a forbidden tool call against Cursor would use a Cursor account, and that was not done. The paths
   read:
   1. The option's help text, in `index.js`: "Force allow commands unless explicitly denied".
   2. The print-mode run in `src/headless.ts` (`7434.index.js`): with `--force`, the decision provider is
      `always-approve-decision-provider`, whose `requestApproval` always approves. If team settings forbid running
      everything, the CLI exits with an error instead. `src/shared/resources.ts` (`6013.index.js`) passes that
      provider to the permission service, the class exported as `kh` from `../local-exec/dist/index.js`.
   3. The executors call that service: `LocalReadExecutor` calls `shouldBlockRead`, `LocalWriteExecutor` and
      `LocalDeleteExecutor` call `shouldBlockWrite`, the shell executors call `shouldBlockShellCommand` and
      `LocalMcpToolExecutor` calls `shouldBlockMcp`. Each checks `deny` before `allow`: `isPathExplicitlyDenied`
      with `"Read"` or `"Write"`, `hasHardDeny` and `isMcpExplicitlyDenied`. A shell command or MCP tool not in
      `allow`, or a write outside the workspace or to a protected or dot file, goes to the decision provider and is
      approved. `shouldBlockRead` ignores `allow` altogether, and an ordinary write inside the workspace needs no
      approval with or without it.
   4. Rule forms: `Shell(...)` or `Bash(...)`, where `*` matches any command; `Read(...)` and `Write(...)` with a
      path glob in which `*` matches any characters, so `**` matches every path; `Mcp(server:tool)`, either part
      `*`. No other rule form exists in this version, and no other executor calls the permission service, so
      Cursor's grep, glob, ls, semantic search, web search and web fetch tools cannot be denied, and `Read(**)`
      covers only the read tool.
   5. In `shouldBlockShellCommand`, a command the parser cannot parse, or in which it finds no command, asks for
      approval before `hasHardDeny` runs; under `--force` it is approved, so `Shell(*)` does not stop it.
5. The session file carries only `permissions`, so no other key of a project's `.cursor/cli.json` reaches the
   session. The CLI merges each project `.cursor/cli.json` against a strict schema whose only key is `permissions`
   (`allow` and `deny`). A file that fails it is not merged: at launch the CLI loads its config with an error
   handler that prints the error and exits with status 1. Keys that change what Cursor does without asking, such as
   `approvalMode` (`unrestricted`), `sandbox` (`mode`, `networkAccess`, `networkAllowlist`) and
   `webFetchDomainAllowlist`, are in the schema of the user's `cli-config.json` only (in `$CURSOR_CONFIG_DIR`, else
   `$XDG_CONFIG_HOME/cursor`, else `~/.cursor`), which a session does not write.
6. The merge replaces arrays, so during a session the session file's `deny` replaces any `permissions.deny` in the
   user's own `cli-config.json`. The managed and project denies stay; the user's own do not. This is unchanged from
   main.

## Related Issues/PRs

1. Issue #2935, Cursor's `.cursor/mcp.json` in a session.
2. Issue #2936, `context_write` in every role's Cursor allowlist.
3. PRs #2837 and #2932: Cursor runs only where the session installed its file. Issue #2937: calls outside an agent
   session.
4. PR #2824 (merged): the in-memory restore of the project's config files.
