<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): Cursor denies a role's missing MCP tools and protected paths

## Overview

miniforge registers its MCP server in `.cursor/mcp.json` under the key `artifact`, and Cursor matches the server part of
an `Mcp(server:tool)` rule against that key. A session's `.cursor/cli.json` named `context`, the server's key in
Claude's `mcp-config.json`, so no MCP rule matched. The rules now name `artifact`, and a role is denied each tool of
that server that its tool policy does not list: the reviewer can no longer call `context_write`. Every host session's
file also denies writes to git metadata and to the agent and session config files miniforge manages, taken from the tool
policy, in three letter cases per path component, and at the targets of links on those paths. It also denies the git
dir and common dir that git reports for the config root. A `.git` file can name a git dir that is not called `.git`,
which the `.git` rules miss: `gitdir: metadata`, or a worktree of a bare repository `main.git`. When git cannot say
where they are, Cursor is refused. Cursor runs with `--force`, which skips the CLI's own protected-path checks, so
these denies are Cursor's only check on those paths. The `cli-args/cursor-args` docstring now says only what the CLI
bundle shows `--force` does.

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
3. `cursor-protected-path-deny` turns the policy's `:tool/managed-config-paths` into `Write(**/P)` and `Write(**/P/**)`
   for `.git` and for each path that no other listed path lies under, each in every spelling with each component as
   written, capitalized or upper-cased (`.Git`, `.GIT`, `.Cursor/cli.json`): 156 rules. Cursor matches a rule against
   the absolute path, so each glob starts with `**/`. Its globs match letter case exactly and have no character classes:
   the `matchGlob` next to `matchesPathEntry` in the bundle's `index.js` (2026.01.23-916f423) escapes every regex
   character but `*`, reads `*` as `.*`, and builds the RegExp with no flags, so `[gG]` would match only that text. On a
   case-insensitive volume, the macOS default, the other spellings name the same files. `.claude`, `.codex`, `.cursor`
   and `.opencode` are listed only so the Claude hook follows a link on them; they get no rule, so a file such as
   `.cursor/rules/x.mdc` stays writable, as under the Claude hook. In Cursor a delete is checked as a write, so the
   rules also stop deletes.
4. `cursor-linked-path-deny`: when `.cursor/cli.json` is written, each of those paths under the config root, and each
   direct entry of those that are directories (`tool-policy/with-children`), is resolved with the Claude hook's link
   following (`tool-policy/follow-links`). Where a link leads elsewhere, `Write(T)` and `Write(T/**)` are added for the
   resolved path and for its canonical form, or the resolved path alone when a link loop leaves no canonical form;
   `write-cursor-permissions!` adds them after the managed denies. The config root is made absolute and normalized first
   (Copilot review), so a `..` in a link target climbs from where the root is; a `..` written in the root itself is
   removed by text, which differs from the kernel only after a link in the root. The bundle's `matchesPathEntry` and
   `matchGlob` both trim a rule's path, so `Write(T)` for a target ending in whitespace would name T without it; such a
   target gets `Write(T*)`, which keeps the whitespace and also matches longer names that start with it. `T/**` keeps
   the whitespace inside the glob. Cursor checks the path as written, with no link followed, so without them a write to
   the target by its own name passed.
5. `cursor-managed-deny` is those rules followed by the secret-file denies (`cursor-permission-deny`). Every host
   session's file gets it (capsule sessions refuse Cursor, Known Limit 10), and a project's deny that repeats one of
   them is not written twice.
6. `cli-args/cursor-args`: the docstring said `--force` is required to write files in print mode. In the bundle,
   ordinary workspace writes pass without it. What `--force` does there: approve every tool call no deny rule
   blocks, including shell, MCP, web search and fetch, and skip the CLI's own protected-path checks. The docstring
   also notes that the session's MCP server likely never loads (Known Limit 1).
7. `cursor-git-dir-deny` (Copilot review of 4b1c175d7): a `.git` file (`gitdir: <path>`) is not a link, so the link
   rules did not follow it, and the `**/.git` rules match only a dir named `.git`. A git dir by another name had no
   rule: `gitdir: metadata`, a `--separate-git-dir`, or a worktree of a bare repository, whose git dir is
   `main.git/worktrees/<name>` and whose common dir `main.git` holds the repository's config and hooks. A linked
   worktree of an ordinary repository was already covered: its dirs are under `<main>/.git`. `git-metadata-dirs` asks
   git, run in the canonical config root, for `--absolute-git-dir` and `--git-common-dir`, as pr-lifecycle's
   `policy-eval.git-dir/metadata` does, so gitfiles, `commondir` and a submodule's `.git/modules` path are all
   handled by git. Git runs with hooks off and without the variables that bind it to one repository. The list copies
   release-executor's `repository-env-vars`, since release-executor depends on the agent through workflow. An answer
   whose first line is not absolute counts as none: a git that does not know `--absolute-git-dir` prints it back and
   exits 0. Each dir gets `Write(D)` and `Write(D/**)` for its canonical path and, when that is under the canonical
   root, for the same path under the root as given. `write-cursor-permissions!` adds them to the file.
8. `write-cursor-permissions-for-session!` (Cursor's check, `cursor-allowlist-refusal`) computes those rules once and
   passes them to the write. When git cannot answer (not a repository, git missing), it writes no file, and the check
   refuses Cursor with `:git-dirs` and the message `:artifact-session/cursor-allowlist-git-dirs`. Every session's
   rewrite, whatever its backend, now runs one `git rev-parse`. The `:linked`,
   `:no-workdir` and `:elsewhere` reasons still come first. Before this, Cursor ran in such a directory with only the
   `.git` rules. The session's first write (`write-mcp-config!`, for every backend) still writes the file then, without
   these rules; Cursor's check rewrites it, or refuses, before every Cursor call.

## Testing

1. New tests in `artifact-session-test`:
   1. `cursor-mcp-rules-name-the-mcp-json-key-test`: every `Mcp(...)` rule in the reviewer's file, six allows and
      one deny, names a key of the `.cursor/mcp.json` the session writes.
   2. `cursor-protected-path-deny-test`: the 156 rules from the shipped policy, none for the link-only directories,
      and `cursor-managed-deny` as those rules then the secret-file denies.
   3. `cursor-mcp-deny-from-each-roles-tool-policy-test`: each role's MCP denies from the shipped policy, and every
      MCP tool denied to an unlisted role.
   4. `cleanup-restores-project-cursor-mcp-json-bytes-test` pins the existing restore: a compact project
      `.cursor/mcp.json` comes back byte for byte after a reviewer session, and a file the session created is deleted.
      It also checks that the session's first write of `.cursor/cli.json` holds exactly the reviewer's one MCP deny. A
      check that only looked for that deny also passed with no role, which denies every MCP tool (pre-push review). The
      second half, a project with no `.cursor/mcp.json`, also passes without `restore-config!`: the fallback
      (`cleanup-cursor-mcp-config!`) deletes a file left with only the session's entry.
2. New namespace `artifact-session-cursor-deny-test`, which matches each rule the way the bundle's `matchGlob` does:
   1. `other-spellings-of-a-protected-path-are-refused-test`: `.Git/config`, `.GIT/HEAD`, `.Cursor/cli.json`,
      `.CURSOR/Cli.json` and others are refused; `.cursor/rules/x.mdc`, `.Cursor/rules/x.mdc` and
      `.github/workflows/ci.yml` are not.
   2. `where-a-link-leads-is-refused-test`: in a worktree reached through a linked directory, `.claude` and `.git` link
      to directories outside by absolute paths, and `.miniforge-session/claude-settings.json` links by a relative path
      to a file in the worktree not yet there. Writes to `settings.json` and `settings.local.json` in the `.claude`
      target, to a file in the `.git` target, and to the file by its followed and its canonical path are refused; other
      files there are not. The root is passed relative to the JVM's working directory, ending in `/.`, and every rule
      names an absolute path. `opencode.json` links to `../oc.json`, which climbs out of the worktree; a write there is
      refused. `.mcp.json` links to `cfg/m.json` (a trailing space): writes to that file by both paths are refused, and
      `cfg/m.json` stays writable. The test's `cursor-denies?` trims a rule's path of the characters JavaScript's `trim`
      removes.
   3. `a-link-loop-still-writes-the-file-test`: `.claude` in a three-link loop has no canonical form; the file is still
      written, with every managed deny.
   4. `a-linked-worktree-denies-its-git-dir-and-common-dir-test`: a worktree made by `git worktree add` in a bare
      repository `main.git`. Cursor's check passes, and the file denies `main.git/worktrees/wt` and `main.git` with
      their `/**`, so writes to its `config`, `hooks/pre-commit` and the worktree's `HEAD` are refused. The managed
      denies alone leave `main.git/config` open.
   5. `a-gitfile-git-dir-is-denied-by-both-names-test`: a `.git` file holding `gitdir: metadata`, the root reached
      through a linked directory. The file denies `metadata` by its canonical path and under the root as given;
      `src/metadata.clj` stays writable.
   6. `an-inherited-git-dir-does-not-answer-test`: with `GIT_DIR` and `GIT_WORK_TREE` naming another repository in
      the environment passed in, `git-metadata-dirs` returns the root's own `.git`. For a plain repository, whose
      common dir git prints as `.git`, the rules name only the root's `.git`. A git that prints back the options it
      does not know (`shell/sh` stubbed) gives no answer.
   7. `cursor-is-refused-where-git-cannot-place-the-root-test`: a temp directory in no repository. Cursor is refused
      with `:git-dirs`, `:conflict` and the catalog's message, and no file is written. Claude is not refused.
3. Changed tests:
   1. `write-cursor-permissions-role-deny-test` now covers the reviewer's `context_write` deny, and
      `write-cursor-permissions-for-session-test` checks that a role's rewrite takes the session's role.
   2. The tests that compared a session file's denies with `cursor-permission-deny` now compare with
      `cursor-managed-deny`, and pass a role.
   3. `cursor-permission-allow-test` expects `Mcp(artifact:context_read)`.
   4. `releaser-cursor-session-denies-shell-test` sets the releaser's role.
   5. The tests that expect Cursor's check to pass, or a session's rewrite to write the file, now run in a git
      repository: `cursor-is-refused-without-its-allowlist-test`, `cursor-is-refused-where-its-allowlist-is-not-test`,
      `write-cursor-permissions-for-session-test`, `session-allow-list-is-the-roles-only-test`,
      `releaser-cursor-session-denies-shell-test`, `session-keeps-cli-json-in-memory-test` and
      `cleanup-restores-project-cursor-mcp-json-bytes-test`. `session-allow-list-is-the-roles-only-test` and
      `releaser-cursor-session-denies-shell-test` expect the git dir rules in the deny set;
      `session-keeps-cli-json-in-memory-test` checks that the role's rewrite is written (pre-push review).
4. Every agent test namespace and the `cli-args` tests: 724 tests, 3603 assertions, 0 failures. After the
   pre-push review's fixes: 724 tests, 3603 assertions, 0 failures. With main merged in through 682173b2a: 725
   tests, 3605 assertions, 0 failures. With the case and link rules: 728 tests, 3627 assertions, 0 failures. After
   Copilot's review of ea6c88ea8, with main merged in through 10cf56bce: 749 tests, 3775 assertions, 0 failures.
   With the git dir rules and main merged in through f16ac2d7d, under babashka: 753 tests, 3797 assertions, 0
   failures, and one error: babashka cannot
   construct `StackOverflowError` (`invoke-catch-rethrows-errors`). That namespace is unchanged here, and CI runs it
   under the JVM.
5. Mutants, each run against the test named, all killed:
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
   11. F8b: the session's first write passes no role, run after the pre-push review's fix to that test, with F8 again
       (`cleanup-restores-project-cursor-mcp-json-bytes-test`).
   12. CV1: no capitalized spelling (`other-spellings-of-a-protected-path-are-refused-test`).
   13. CV2: no upper-cased spelling (`other-spellings-of-a-protected-path-are-refused-test`).
   14. LK1: no link-target rules in the file (`where-a-link-leads-is-refused-test`).
   15. LK2: the entries of a managed directory not followed (`where-a-link-leads-is-refused-test`).
   16. LK3: no rule for a target's canonical form (`where-a-link-leads-is-refused-test`).
   17. LK4: rules for paths no link leads from (`write-cursor-permissions-test`).
   18. LK5: no `T/**` rule below a link target (`where-a-link-leads-is-refused-test`).
   19. LK6: `.git` left out of the link targets (`where-a-link-leads-is-refused-test`).
   20. LK7: a link loop's failed canonical form not caught (`a-link-loop-still-writes-the-file-test`).
   21. AB1: a relative root not made absolute (`where-a-link-leads-is-refused-test`).
   22. TW1: no `*` after a target ending in whitespace (`where-a-link-leads-is-refused-test`).
   23. NM1: the root made absolute but not normalized (`where-a-link-leads-is-refused-test`).

   All 23 run after Copilot's review of ea6c88ea8, with main merged in through 10cf56bce, all killed; LK5's edit now
   names the `rules` binding; F4's edit now names the new `leaf?` binding.

   All 23 again with the git dir rules, under babashka: all killed. F7's edit now names the session rewrite as
   re-indented; TW1's names the `rules` binding of `cursor-linked-path-deny`.

   For the git dir rules, eleven more, under babashka, all killed, and killed again with main merged in through
   f16ac2d7d. The 23 above ran on the same source of the changed files before that merge, which touched none of them:
   1. GD1: the git dir gets no rule (`a-linked-worktree-denies-its-git-dir-and-common-dir-test`).
   2. GD2: the common dir gets no rule (the same test).
   3. GD3: an inherited `GIT_DIR` answers (`an-inherited-git-dir-does-not-answer-test`).
   4. GD4: the session file is written when git cannot answer
      (`cursor-is-refused-where-git-cannot-place-the-root-test`).
   5. GD5: no rule under the root as given (`a-gitfile-git-dir-is-denied-by-both-names-test`).
   6. GD6: no rule for the canonical path (`a-linked-worktree-denies-its-git-dir-and-common-dir-test`).
   7. GD7: the check lets Cursor run with no file (`cursor-is-refused-where-git-cannot-place-the-root-test`).
   8. GD8: the file leaves out the git dir rules (`a-linked-worktree-denies-its-git-dir-and-common-dir-test`).
   9. GD9: a relative common dir taken from the JVM's directory (`an-inherited-git-dir-does-not-answer-test`).
   10. GD10: every missing file is called linked (`cursor-is-refused-where-git-cannot-place-the-root-test`).
   11. GD11: an option git printed back taken as the git dir (`an-inherited-git-dir-does-not-answer-test`).

   Not run as mutants: dropping `core.hooksPath=/dev/null` from the git call, which is equivalent since `rev-parse`
   runs no hook; and asking git in the root as given rather than its canonical form, which differs only for a root
   holding `<link>/..`, a case no test builds. The whitespace branch of `write-deny-rules` is not reached by a git
   dir in any test.

## Known Limits

1. The MCP server probably never loads under Cursor. miniforge does not pass `--approve-mcps`, and the bundle
   silently skips an MCP server missing from `mcp-approvals.json`, which is keyed by a hash of the server's config;
   that config holds the per-session `--artifact-dir`. If so, the `Mcp(...)` rules never apply. This is inferred
   from the bundle, not run.
2. Cursor's grep and ls tools have no permission check in the bundle and take absolute paths, so any role can search
   and list files outside the worktree. Only `.cursorignore` applies.
3. Web search and fetch run unchecked under `--force`; no Cursor rule form covers them.
4. Cursor matches globs case-sensitively and has no character classes, so the rules list each component as written,
   capitalized and upper-cased. On a case-insensitive volume, the macOS default, a mixed spelling such as `.gIt/config`
   or `.cUrsor/cli.json` still gets past the denies, as does another spelling of a link target. So does a non-ASCII
   letter the volume folds to an ASCII one: on APFS, `.curſor/cli.json` (U+017F for `s`) opens `.cursor/cli.json`.
   Whether the Claude hook refuses that spelling was not checked. The shell can also write these paths for the roles
   that keep it, the implementer and the tester.
5. The globs match at any depth, so a nested file such as `packages/a/opencode.json` is also denied; the Claude hook
   protects only the worktree-root path.
6. `context_write` itself still checks only that the path stays inside the worktree. A role allowed to call it can
   write `.cursor/cli.json` through it, if the MCP server loads.
7. Cursor checks a deny rule against the path as written, resolved but with no link followed. The link-target rules
   cover the symbolic links from protected paths that are on disk when `.cursor/cli.json` is written, which happens
   before each LLM call. Not denied: a link the agent makes during a Cursor run; a hard link; a target reached by a name
   other than its followed or canonical path; and a link elsewhere in the worktree that leads to a protected path, such
   as `tools/hooks -> ../.git/hooks`, since Cursor checks the link's own path. The Claude hook refuses that last case
   (pr-lifecycle's `safe-worktree-path`, through `git-dir/symlink-on-path?`) and resolves links under
   `:tool/managed-config-paths` at each call. A target whose name holds a line feed, carriage return, U+2028 or U+2029
   gets no rule that parses: Cursor's rule pattern does not match across them. A protected directory linked to the
   worktree or above it gives a rule that denies every write there; for a managed config directory, such as
   `.miniforge-session`, the Claude hook refuses those writes too (`managed-config-aliases`), but not for `.git`.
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
15. The Claude hook also refuses writes to the hooks directory `core.hooksPath` names (`safe-worktree-path`, through
    `git-dir/reaches-metadata?`) and to untracked targets of links inside `.git`. Cursor gets no rule for either:
    `cursor-linked-path-deny` follows only the direct entries of `.git`, and `cursor-git-dir-deny` asks git for the
    git dir and common dir only.
16. The git dir rules name the paths git reports when `.cursor/cli.json` is written, in the letter case git prints.
    On a case-insensitive volume another spelling of any component of such a path passes, as for the link-target
    rules (Known Limit 4): `METADATA/config` opens `metadata/config`. A git dir reached by another name, such as
    through a link outside the worktree, gets no rule. A repository nested inside the worktree gets no git dir rule
    unless its git dir is named `.git`; only the config root's own repository is asked.
17. Every session's `.cursor/cli.json`, whatever its backend, now names absolute host paths: the git dir and common
    dir. A role that commits that file during its session would publish them. Committing the file was possible
    before; the absolute paths are new.
