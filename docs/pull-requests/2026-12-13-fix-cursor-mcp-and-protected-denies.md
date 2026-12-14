<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): Cursor denies a role's missing MCP tools and protected paths

## Overview

miniforge registers its MCP server in `.cursor/mcp.json` under the key `artifact`, and Cursor matches the server
part of an `Mcp(server:tool)` rule against that key. A session's `.cursor/cli.json` named `context`, the server's
key in Claude's `mcp-config.json`, so no MCP rule matched. The rules now name `artifact`, and a role is denied each
tool of that server that its tool policy does not list: the reviewer can no longer call `context_write`. Every host
session's file also denies writes to git metadata and to the agent and session config files miniforge manages, taken
from the tool policy. Cursor runs with `--force`, which skips the CLI's own protected-path checks, so these denies
are Cursor's only check on those paths. The `cli-args/cursor-args` docstring now says only what the CLI bundle shows
`--force` does.

Part of #2936: this fixes its first half, the `context_write` deny for a role whose tool policy lacks it. The second
half, `context_write` refusing agent config paths for every role, is left (Known Limit 6).

PR #2951 squash-merged as d5332a23f, so this PR is based on main, merged in. Not part of the PR #2263 stack.

## Motivation

The review of PR #2951 traced the installed Cursor CLI bundle (2026.01.23-916f423). It found the MCP rule key
mismatch, that a reviewer under Cursor could still write through `context_write` (#2936), and that `--force` turns
off Cursor's protected-path checks.

## Changes in Detail

1. `mcp-tool->cursor-permission` turns each `mcp-tools` MCP entry into `Mcp(artifact:<tool>)`. `artifact` is the
   key `write-cursor-mcp-config!` writes in `.cursor/mcp.json` and `cleanup-cursor-mcp-config!` removes, and every
   MCP entry there is a tool of that one server. The key stays a literal in each of the three places: a shared def
   in `cli_config.clj` would add a fourth layer to the file (SL003). `cursor-mcp-rules-name-the-mcp-json-key-test`
   checks that every rule names the key the config holds.
2. `cursor-mcp-role-deny` denies each `mcp-tools` MCP tool that the role's tool-policy set (`role-allowed-tools`)
   does not list by its Claude name, `mcp__context__<tool>`. That is `Mcp(artifact:context_write)` for the reviewer
   and nothing for the planner, implementer, tester and releaser. A role the policy does not list is denied every
   MCP tool, as the Claude hook refuses every tool for such a role. Only the MCP half of that is mirrored
   (Known Limit 9). `write-cursor-permissions!` now takes the role,
   and both callers in `artifact-session` pass `(:role session)`.
3. `cursor-protected-path-deny` turns the policy's `:tool/managed-config-paths` into `Write(**/P)` and
   `Write(**/P/**)` for `.git` and for each path that no other listed path lies under: 24 rules. Cursor matches a
   rule against the absolute path, so each glob starts with `**/`. `.claude`, `.codex`, `.cursor` and `.opencode`
   are listed only so the Claude hook follows a link on them; they get no rule, so a file such as
   `.cursor/rules/x.mdc` stays writable, as under the Claude hook. In Cursor a delete is checked as a write, so the
   rules also stop deletes.
4. `cursor-managed-deny` is those rules followed by the secret-file denies (`cursor-permission-deny`). Every host
   session's file gets it (capsule sessions refuse Cursor, Known Limit 10), and a project's deny that repeats one of
   them is not written twice.
5. `cli-args/cursor-args`: the docstring said `--force` is required to write files in print mode. In the bundle,
   ordinary workspace writes pass without it. What `--force` does there: approve every tool call no deny rule
   blocks, including shell, MCP, web search and fetch, and skip the CLI's own protected-path checks. The docstring
   also notes that the session's MCP server likely never loads (Known Limit 1).

## Testing

1. New tests in `artifact-session-test`:
   1. `cursor-mcp-rules-name-the-mcp-json-key-test`: every `Mcp(...)` rule in the reviewer's file, six allows and
      one deny, names a key of the `.cursor/mcp.json` the session writes.
   2. `cursor-protected-path-deny-test`: the 24 rules from the shipped policy, none for the link-only directories,
      and `cursor-managed-deny` as those rules then the secret-file denies.
   3. `cursor-mcp-deny-from-each-roles-tool-policy-test`: each role's MCP denies from the shipped policy, and every
      MCP tool denied to an unlisted role.
   4. `cleanup-restores-project-cursor-mcp-json-bytes-test` pins the existing restore: a compact project
      `.cursor/mcp.json` comes back byte for byte after a reviewer session, and a file the session created is
      deleted. It also checks that the session's first write of `.cursor/cli.json` holds exactly the reviewer's one MCP
            deny. A check that only looked for that deny also passed with no role, which denies every MCP tool
      (pre-push review). The second half, a project with no `.cursor/mcp.json`, also passes without
      `restore-config!`: the fallback (`cleanup-cursor-mcp-config!`) deletes a file left with only the session's
      entry.
2. Changed tests:
   1. `write-cursor-permissions-role-deny-test` now covers the reviewer's `context_write` deny, and
      `write-cursor-permissions-for-session-test` checks that a role's rewrite takes the session's role.
   2. The tests that compared a session file's denies with `cursor-permission-deny` now compare with
      `cursor-managed-deny`, and pass a role.
   3. `cursor-permission-allow-test` expects `Mcp(artifact:context_read)`.
   4. `releaser-cursor-session-denies-shell-test` sets the releaser's role.
3. Every agent test namespace and the `cli-args` tests: 724 tests, 3603 assertions, 0 failures. After the
   pre-push review's fixes: 724 tests, 3603 assertions, 0 failures. With main merged in through 682173b2a: 725
   tests, 3605 assertions, 0 failures.
4. Mutants, each run against the test named, all killed:
   1. F1: `Mcp` rules name `:mcp/server` again (`cursor-mcp-rules-name-the-mcp-json-key-test`).
   2. F2: no MCP role deny in the file (`write-cursor-permissions-role-deny-test`).
   3. F2b: every MCP tool denied to every role (`cursor-mcp-deny-from-each-roles-tool-policy-test`).
   4. F2c: the file's MCP deny ignores the role (`write-cursor-permissions-role-deny-test`).
   5. F3: no protected-path deny in the file (`write-cursor-permissions-test`).
   6. F4: the link-only directories get rules (`cursor-protected-path-deny-test`).
   7. F5: `.git` left out (`cursor-protected-path-deny-test`).
   8. F6: cleanup rewrites `.cursor/mcp.json` instead of restoring its bytes
      (`cleanup-restores-project-cursor-mcp-json-bytes-test`).
   9. F7: a role's rewrite ignores the session's role (`write-cursor-permissions-for-session-test`).
      10. F8: the session's first write ignores its role (`cleanup-restores-project-cursor-mcp-json-bytes-test`).
   10. F8b: the session's first write passes no role, run after the pre-push review's fix to that test, with F8
       again (`cleanup-restores-project-cursor-mcp-json-bytes-test`).

## Known Limits

1. The MCP server probably never loads under Cursor. miniforge does not pass `--approve-mcps`, and the bundle
   silently skips an MCP server missing from `mcp-approvals.json`, which is keyed by a hash of the server's config;
   that config holds the per-session `--artifact-dir`. If so, the `Mcp(...)` rules never apply. This is inferred
   from the bundle, not run.
2. Cursor's grep and ls tools have no permission check in the bundle and take absolute paths, so any role can search
   and list files outside the worktree. Only `.cursorignore` applies.
3. Web search and fetch run unchecked under `--force`; no Cursor rule form covers them.
4. Cursor matches globs case-sensitively. On a case-insensitive volume, the macOS default, another spelling such as
   `.GIT/config` or `.Cursor/cli.json` gets past the denies. The shell can also write these paths for the roles that
   keep it, the implementer and the tester.
5. The globs match at any depth, so a nested file such as `packages/a/opencode.json` is also denied; the Claude hook
   protects only the worktree-root path.
6. `context_write` itself still checks only that the path stays inside the worktree. A role allowed to call it can
   write `.cursor/cli.json` through it, if the MCP server loads.
7. Cursor checks a deny rule against the path as written, resolved but with no link followed. A write through a
   symbolic or hard link that leads to a protected path is not denied. The Claude hook resolves links under
   `:tool/managed-config-paths`.
8. Only the tools of miniforge's own server get MCP denies. A tool of another server in the project's or the user's
   `.cursor/mcp.json` is denied to no role, while the Claude hook refuses every `mcp__<other>__` tool. Whether such
   a server loads depends on Cursor's approvals file, as in Known Limit 1.
9. A session without a role gets only the MCP half of the Claude hook's refuse-everything: Cursor's write, read and
   shell tools stay open unless `disallowed-tools` names them, as before this PR. This applies to
   `with-artifact-session`, which has no caller in `src`, and to `with-session` when the context has no
   `:agent/role`.
10. Capsule sessions get no Cursor permission file: `write-capsule-mcp-config!` writes no `.cursor` file, and
    `write-cursor-permissions-for-session!` skips a capsule session. Since #2975, merged in from main,
    `cursor-allowlist-refusal` refuses Cursor in every capsule session (`:capsule-unenforced`), so no capsule session
    runs Cursor without these denies. #2975's Known Limit 3 names two governed agent calls that build no session
    and do not reach that check (merge resolution and the gate's semantic judge).
11. `.cursor/mcp.json` comes back byte for byte only while it still holds what the session wrote. Otherwise cleanup
    removes the `artifact` entry and writes the rest back reformatted (`cleanup-cursor-mcp-config!`). The
    implementer and the tester can change the file through the shell (Known Limit 4).
12. No rule covers files outside the worktree, such as the session directory under the system temp directory
    (`artifact.edn`, `answers.edn`, `context-cache.edn`, `mcp-config.json`). Whether Cursor's write tool reaches
    outside the workspace under
    `--force` was not checked in the bundle.
13. The MCP denies follow `mcp-tools`, the list miniforge approves for every session, not the server's tool registry
    (`mcp-context-server/tool-registry.edn`). Both list the same six tools today; a tool added only to the registry
    would be denied to no role.
14. Nothing was run against a live Cursor CLI.
