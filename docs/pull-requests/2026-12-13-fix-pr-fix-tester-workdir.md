<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): start the tester's agent CLI in the task worktree

## Overview

PR 1c of 17 that replace PR #2263. Based on PR 1b (`fix/pr-fix-cursor-launch-dir`).

The tester's agent CLI started in the JVM's working directory, not in the task worktree. The tester asks it to write
test files by relative path, so those files landed in the JVM's working directory. When miniforge works on its own
repository, that is the operator's own checkout, not the task's worktree. This PR passes the session's worktree as
the tester's `:workdir`, as the planner, implementer and reviewer already do, so the CLI starts in the worktree and
relative writes land there.

This also lifts PR 1b's refusal of the tester under Cursor: Cursor now starts where the session installed its
allowlist. The releaser is not changed and stays refused under Cursor (PR 1b, Known Limits).

## Motivation

1. The tester's prompt asks the CLI to write its tests "directly to the appropriate test files", and its system
   prompt names them by relative path (`test/namespace/file_test.clj`). With no `:workdir`, Claude, Codex, Cursor
   and OpenCode resolve such a path against the JVM's working directory. The comment in `planner/session.clj`
   records the same bug for `.miniforge/plan.edn`, which was fixed the same way.
2. The session's PreToolUse hook judges a relative Write against its `--root`, the session's worktree, while the CLI
   resolved it against its own start directory. Starting the CLI in the worktree makes the two agree.
3. PR 1b refuses Cursor when it would start outside the session's config root (`:elsewhere`). That was every tester
   call whose worktree is not the JVM's working directory.

## Changes in Detail

1. `tester/invoke-tester-session` adds the session's `:workdir` to the LLM options. The same options go to
   `cursor-allowlist-refusal` and to the LLM call, so the check judges the directory Cursor starts in.
2. Every session has a `:workdir`: `create-session!` falls back to the JVM's working directory, and a capsule session
   has its own. So a tester run without a worktree starts where it did before, and the options always carry the key.
   The streamed and the plain LLM call take the same options.

## Testing Plan

1. `tester-workdir-test/a-relative-write-lands-in-the-worktree-test` invokes the tester in a real artifact session
   on a temporary git repository, once with a Claude client and once with a Cursor client. Each client's CLI is a
   stub: a real `sh` child process, started in the request's `:workdir`, or in the JVM's working directory when there
   is none, as the LLM client starts its CLI. The stub writes a file by a relative path. For each backend the test
   asserts that the CLI ran once, that the file is in the worktree, and that the JVM's working directory has no such
   file. The file name is new on each run, and the test deletes it from both places.
2. Mutant T1, the tester passing no `:workdir`: killed. Under Claude the file lands in the JVM's working directory;
   under Cursor the tester is refused (`:elsewhere`) and the CLI never runs.
3. Every agent test namespace: 667 tests, 3298 assertions, 0 failures, with main merged in.

## Deployment Plan

No migration. The tester's agent CLI now starts in the task worktree:

1. Claude and OpenCode resolve relative reads and writes in the worktree.
2. Codex now reads the session's MCP block in the worktree's `.codex/config.toml`. The block sets `required = true`,
   so Codex fails loudly when the context server cannot start, rather than running without it. This is intended.
   Codex's writable sandbox moves from the JVM's working directory to the worktree.
3. Cursor runs the tester again when its session has an explicit worktree.

## Security Considerations

The tester's CLI no longer writes into the operator's checkout by relative path. Its session hook judges every
Write against the worktree, as before.

## Known Limits

1. The hook command's last fallback, a bare `bb miniforge` (`cli-config/resolve-miniforge-command`), reads the
   `bb.edn` of the directory the agent CLI starts in. It is reached only when `MINIFORGE_CMD` is unset, no
   miniforge `bb.edn` sits above the JVM's working directory, and neither `mf` nor `miniforge` is on PATH. After this
   PR that directory is the task worktree for the tester, as it already is for the planner, implementer and
   reviewer, so a worktree whose `bb.edn` defines a `miniforge` task would run that task as the hook.
2. The releaser still passes no `:workdir` and stays refused under Cursor (PR 1b, Known Limits).
3. Under Claude, Codex and OpenCode, the releaser and the LLM calls made outside a session (the reviewer's
   enumeration retries and the curator's report) still start their CLI in the JVM's working directory. This PR
   changes the tester only.
4. The test drives the plain LLM call. The streamed call takes the same `mcp-opts`, so it is not tested separately.

## Related Issues/PRs

Part of a stack of 17 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR
budget. Each PR is based on the one before it; the code comes from PR #2263's head, 5cded3c14, with review fixes
added. This is PR 1c.

1. PR 0, `refactor/pr-fix-recovery-strata`: the hook's stratum autofix of submission_recovery.clj, alone.
2. PR 1, `fix/pr-fix-agent-config-files`: agent CLI config files restored byte for byte, never through a link.
3. PR 1b, `fix/pr-fix-cursor-launch-dir`: Cursor runs only where a session installed its allowlist; calls outside a
   session refuse it.
4. PR 1c, `fix/pr-fix-tester-workdir`: the tester's agent CLI starts in the task worktree (this PR).
5. PR 2, `fix/pr-fix-agent-role-files`: role files put back after a session; the caller's check after each session.
6. PR 2b, `fix/pr-fix-session-check-once`: the session check runs once per session and any result stops the turn; no
   curator for it.
7. PR 3, `fix/pr-fix-gates-and-head`: fix gates read the PR worktree; a session that moves HEAD is refused.
8. PR 4, `fix/pr-fix-push-by-id`: the checked fix commit is pushed by its id; host-side git refuses ext.
9. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
10. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read
    (library).
11. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the commit and
    push.
12. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its
    config.
13. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are
    digested.
14. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix
    lock.
15. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
16. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
17. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and
    --approve-config.

## Checklist

- [x] New assertions fail on the base branch
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
