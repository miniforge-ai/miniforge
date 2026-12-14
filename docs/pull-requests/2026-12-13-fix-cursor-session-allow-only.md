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
or `MultiEdit`, `Shell(*)` for `Bash`, and `Read(**)` for `Read` when the role also drops writes. The managed denies
and the project's denies stay.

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
   `cursor-allowlist-refusal` get: reviewer `Read(**)`, `Shell(*)` and `Write(**)`; planner `Shell(*)`;
   implementer and tester none; releaser `Shell(*)`. `Read(**)` goes only to a role that is also denied `Write(**)`.
   Cursor's edit tool can fail on a read denial (Known Limit 4.4), so the deny would likely stop the implementer's,
   tester's and planner's edits. And a role that can write a file can already read it: a delete sends the file's
   content to Cursor's server, and Cursor's grep returns its lines. Calls with no session, such as the reviewer's
   retries and the curator's, install no file, and the refusal turns Cursor away. A rewrite keeps the
   denies already in the file, so they only grow within a session.
3. `permissions.allow` is `cursor-permission-allow` of the role's tools and disallowed tools, and nothing else.
4. The session file holds `permissions`, with only `allow` and `deny`, and no other key. The Cursor CLI accepts no
   other top-level key from a project file and exits when it finds one (Known Limit 5), so a project key such as
   `approvalMode` would have stopped every Cursor call in the session. An unknown key inside `permissions` the CLI
   drops. A project file whose top level is not a JSON
   object used to make the writer throw; the session now writes a valid file over it, and cleanup restores it.
5. Docstrings that called the allowlist default-deny now say what `--force` does: `cli-args/cursor-args`,
   `cursor-permission-allow`, `write-cursor-permissions!` and `write-mcp-config!`. The tester's, planner's and
   reviewer's comments and `submission-recovery`'s docstring say the disallow list becomes deny rules.
6. The releaser gets `releaser-disallowed-tools`, `["Bash"]`, in its `mcp-opts`: its hook tool policy gives it no
   shell, and under Cursor it kept one. Edit and MultiEdit stay off the list, since Cursor folds them into the
   `Write(**)` rule the releaser needs for its PR drafts; the hook refuses them under Claude. The pre-commit stratum
   fix then moved `release-summary` above `invoke-releaser-session`, now stratum 1, and gave the releaser tests
   stratum metadata in place of their Layer headings. Both files read back as the same top-level forms.
7. Main is merged in, bringing PR #2837's launch-directory refusal and its releaser call, and again after PR #2932,
   which starts the tester in its worktree and refuses a Cursor call with no `:workdir`. The conflicts were the
   tester's and planner's comments; each merge keeps main's code with this PR's comment text.
8. The backup and restore are unchanged.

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
   get the managed denies only. Implementer-shaped and tester-shaped roles, which keep `Write(**)`, get no
   `Read(**)`; a planner-shaped role gets only `Shell(*)`; a role that drops `Read` and `Edit` gets `Read(**)` and
   `Write(**)`. `cursor-role-deny-from-each-roles-own-list-test` takes each role's own `disallowed-tools` var
   (reviewer, planner, implementer, tester, releaser), so a change to a role's list that changes its Cursor denies
   fails a test.
2. `artifact-session-test/session-allow-list-is-the-roles-only-test` runs a real session on a directory whose
   `.cursor/cli.json` allows `Shell(*)`, `Write(**)` and `Read(**)`, denies `Shell(rm)`, has a `comment` key in
   `permissions` and sets `approvalMode` to `unrestricted`. The session's first write, which applies no role's
   disallowed tools, has the managed allow set with no project allow carried in, and `permissions` is its only key.
   After disallowed tools that block writes (`Write`, `Edit`, `MultiEdit`) are applied, the allow list equals the
   role's rules, the deny list is `Shell(rm)`, `Write(**)` and the managed denies, `permissions` is the only key and
   holds only `allow` and `deny`. After `cleanup-session!` the file holds the project's exact bytes.
3. `releaser-test/releaser-cursor-session-denies-shell-test` runs the releaser's session body on a real host
   session with the LLM call stubbed: the LLM call gets `:disallowed-tools ["Bash"]`, the session file's deny list
   is the managed denies and `Shell(*)`, and `Write(**)` stays in `allow`.
4. Every agent test namespace, with main merged in after PR #2932, and the `cli-args` tests: 707 tests, 3484
   assertions, 0 failures.
5. Mutation check: 11 mutants, all killed. The role's deny rules dropped (R1), derived from the allowed set (R2) or
   from the allowed set's native tools (R2b); the project's allow rules carried into the session file again (U1)
   or kept only on a write with no disallowed tools (U2); the project's other keys kept in the session file (U3) or
   inside `permissions` (U4). R2 fails the test by throwing, since the deny mapping takes tool names and
   `mcp-tools` holds MCP maps; R2b fails its assertions. RL1 empties `releaser-disallowed-tools`. R2b and RL1
   ran after main was merged, each against its own test. RD1 emits `Read(**)` for every role that drops `Read`,
   and RD2 for none; each ran against the role-deny test. RV1 drops `Write`, `Edit` and `MultiEdit` from
   `reviewer-disallowed-tools` and ran against the role-list test.

## Deployment Plan

No migration. Cursor roles now lose the native tools their role drops that Cursor has a rule for, as Claude roles
already do with `--disallowedTools`. The reviewer can no longer run shell commands, write files or use Cursor's read
tool natively (Known Limits 2 and 4 cover what remains), and the planner and releaser can no longer run shell
commands. Cursor's grep still returns file lines. The implementer, tester and planner keep the read tool, because
Cursor's edit tool can fail on a read denial; the implementer and tester keep shell. A Cursor
run that relied on what a role now denies will behave differently. A project that relied on its own
`.cursor/cli.json` allow rules inside a miniforge session no longer gets them there; it keeps them outside sessions.

## Security Considerations

Under `--force` the deny list is the only restriction the session file places on Cursor. A role run under Cursor
can no longer use a native tool its role drops when Cursor has a rule for it, whatever the repository's
`.cursor/cli.json` says. Known Limits 4 and 7 list what the deny rules do not cover.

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
   2. The run in `src/run-agent.tsx` (`7434.index.js`): with `--force`, or with `approvalMode` set to
      `unrestricted` in the user's config, the decision provider is `always-approve-decision-provider`, whose
      `requestApproval` always approves. If team settings forbid running everything, the CLI exits with an error
      instead. `src/shared/resources.ts` (`6013.index.js`) passes that
      provider to the permission service, the class exported as `kh` from `../local-exec/dist/index.js`.
   3. The executors call that service: `LocalReadExecutor` calls `shouldBlockRead`, `LocalWriteExecutor` and
      `LocalDeleteExecutor` call `shouldBlockWrite`, the shell executors call `shouldBlockShellCommand` and
      `LocalMcpToolExecutor` calls `shouldBlockMcp`. Each checks `deny` before `allow`: `isPathExplicitlyDenied`
      with `"Read"` or `"Write"`, `hasHardDeny` and `isMcpExplicitlyDenied`. A shell command or MCP tool not in
      `allow`, or a write outside the workspace or to a protected or dot file, goes to the decision provider and is
      approved. `shouldBlockRead` ignores `allow` altogether, and an ordinary write inside the workspace needs no
      approval with or without it.
   4. Rule forms: `Shell(...)` or `Bash(...)`, where `*` matches any command; `Read(...)` and `Write(...)` with a
      path glob in which `*` matches any characters but a line break, so `**` matches every path without one;
      `Mcp(server:tool)`, either part `*`. A path holding a line break (`\n`, `\r`, U+2028 or U+2029) matches
      neither `Read(**)` nor `Write(**)`. No other rule form exists in this version, and no other executor calls
      the permission service, so Cursor's grep, glob, ls, semantic search, web search and web fetch tools cannot be
      denied. In the client, `Read(**)` covers only the read tool: the write and delete executors read the old file
      with no read check. Cursor's edit tool runs on its server, and `agent.v1.EditResult` has a
      `read_permission_denied` case next to `write_permission_denied`, with `EditSuccess` carrying the file's prior
      content, so the server reads the file through the read executor before an edit. That last step is inferred;
      the server's code is not in the bundle.
   5. In `shouldBlockShellCommand`, a command the parser cannot parse, or in which it finds no command, asks for
      approval before `hasHardDeny` runs; under `--force` it is approved, so `Shell(*)` does not stop it.
   6. `LocalReadMcpResourceExecutor`, given a download path, joins it to the project directory with only its leading
      slashes removed and writes an MCP server's resource there, without calling the permission service. So
      `Write(**)` does not cover it, and a path with `..` can land outside the project directory. miniforge's
      context server serves tools only; a project's other servers (Known Limit 1) could serve resources. Issue
      #2962.
   7. Cursor's server sends each shell call to the CLI as `ExecServerMessage.shell_args` or `shell_stream_args`,
      both `agent.v1.ShellArgs`. When its `skip_approval` field is set, `LocalShellExecutor` and
      `LocalShellStreamExecutor` skip `shouldBlockShellCommand`, deny rules included. The CLI sets that field only
      for the `printenv` its headless run uses to capture the environment. The server builds `skip_approval` and
      also `parsing_result`, the parsed commands the deny rules are matched against, so `Shell(*)` holds only as far
      as Cursor's server builds both honestly. Whether a model argument reaches either field cannot be told from the
      bundle.
5. The session file carries only `permissions`, so no other key of a project's `.cursor/cli.json` reaches the
   session. The CLI merges each project `.cursor/cli.json` against a strict schema whose only key is `permissions`
   (`allow` and `deny`). A file that fails it is not merged: at launch the CLI loads its config with an error
   handler that prints the error and exits with status 1. Keys that change what Cursor does without asking, such as
   `approvalMode` (`unrestricted`), `sandbox` (`mode`, `networkAccess`, `networkAllowlist`) and
   `webFetchDomainAllowlist`, are in the schema of the user's `cli-config.json` only (in `$CURSOR_CONFIG_DIR`, else
   `$XDG_CONFIG_HOME/cursor`, else `~/.cursor`), which a session does not write. Only the top level is strict: an
   unknown key inside `permissions` is dropped, not refused.
6. The merge replaces arrays, so during a session the session file's `deny` replaces any `permissions.deny` in the
   user's own `cli-config.json`. The managed and project denies stay; the user's own do not. This is unchanged from
   main.
7. Role deny rules come only from the `disallowed-tools` vectors, not from the tool policy the Claude hook enforces
   (`config/agent/tool-policy.edn`), so a tool the policy refuses that is not in a role's vector stays open under
   Cursor. A capsule session writes no `.cursor/cli.json` (`write-cursor-permissions-for-session!` and
   `write-capsule-mcp-config!` skip it); the governed-mode capsule work refuses Cursor in the capsule's exec
   functions, not yet open.
8. `:disallowed-tools` reaches only `cli-args/claude-args` (`--disallowedTools`). `codex-args` does not read it, so
   under Codex a role's disallowed tools, the releaser's `Bash` included, are not passed to the CLI. Codex runs
   with `--sandbox=workspace-write`, so a reviewer or planner on Codex can run shell commands and write workspace
   files, the gap Cursor had. Issue #2969 tracks it. OpenCode's permissions come from the tool policy.

## Related Issues/PRs

1. Issue #2935, Cursor's `.cursor/mcp.json` in a session.
2. Issue #2936, `context_write` in every role's Cursor allowlist.
3. PRs #2837 and #2932: Cursor runs only where the session installed its file. Issue #2937: calls outside an agent
   session.
4. PR #2824 (merged): the in-memory restore of the project's config files.
5. Issue #2962: MCP resource downloads write files without a permission check.
6. Issue #2969: Codex sessions ignore each role's disallowed tools.
