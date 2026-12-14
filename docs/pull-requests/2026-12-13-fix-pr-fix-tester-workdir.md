<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): start the tester's agent CLI in the task worktree

## Overview

PR 1c of 18 that replace PR #2263. PR 1b merged as #2837 (fd916e382), so this PR is now based on main.

The tester's agent CLI started in the JVM's working directory, not in the task worktree. The tester asks it to write
test files by relative path, so those files landed in the JVM's working directory. When miniforge works on its own
repository, that is the operator's own checkout, not the task's worktree. This PR passes the session's worktree as
the tester's `:workdir`, as the planner, implementer and reviewer already do, so the CLI starts in the worktree and
relative writes land there.

This also lifts PR 1b's refusal of the tester under Cursor: Cursor now starts where the session installed its
allowlist. The releaser is not changed and stays refused under Cursor (PR 1b, Known Limits).

It also refuses a Cursor call that passes no `:workdir` (PR #2837 review thread 4907460528). Such a call inherits
the JVM's working directory, which PR 1b's check resolved by path through `user.dir`. If the JVM's start directory
was moved and replaced, the check judged the replacement while Cursor started in the moved directory and read its
`.cursor/cli.json`. The fix is here because PR 1b is at its 600-line limit.

It also fixes PR 1b's split reviews (PR #2837 review thread 4907758628). When a split ran without reporting its
usage and a later split was refused, the combined failure took its usage markers from the refusal alone, so the
review's token count and cost read as measured. A split that used tokens and reported no cost now leaves the
cost incomplete too (Copilot's overview of this PR): a backend can report exact usage with no cost.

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
3. `cursor-allowlist-refusal` refuses a Cursor call whose options carry no `:workdir`, with the new reason
   `:no-workdir` and its own message, after the `:missing` and `:linked` checks. A call with a `:workdir` starts
   where that path resolves, as the check does, so the tester (item 1) and the planner, implementer and reviewer,
   which pass theirs, are judged on the directory Cursor starts in. Every call that goes through the check without
   one, the releaser's included, is refused under Cursor. Claude, Codex and OpenCode are not checked and do not
   change.
4. `reviewer.combine/combine-normalized-review-results` marks a failed combined result `:usage-unavailable?` when
   any split is, and `:cost-unavailable?` when any split's cost is unreported (`cost-unreported?`): marked so, or run
   (it used tokens, or its usage is unknown) with no cost reported, the rule `implementer/cost-known?` applies to its
   turns. A backend can report exact usage with no cost: the HTTP backend leaves the cost absent when its cost table
   cannot price the call (`cost-estimate/known-estimate`), and `normalize-llm-result` keeps it absent. A refused
   split that spent nothing is not counted. It took both from the split it names,
   which PR 1b made the refused one when a split is refused, so an earlier split that ran without reporting usage
   was lost, and the summed cost of the other splits read as the whole. The reviewer's error result reports both
   markers in its `:metrics`.

## Testing Plan

1. `tester-workdir-test/a-relative-write-lands-in-the-worktree-test` invokes the tester in a real artifact session
   on a temporary git repository, once with a Claude client and once with a Cursor client. Each client's CLI is a
   stub: a real `sh` child process, started in the request's `:workdir`, or in the JVM's working directory when there
   is none, as the LLM client starts its CLI. The stub writes a file by a relative path. For each backend the test
   asserts that the CLI ran once, that the file is in the worktree, and that the JVM's working directory has no such
   file. The file name is new on each run, and the test deletes it from both places.
2. Mutant T1, the tester passing no `:workdir`: killed. Under Claude the file lands in the JVM's working directory;
   under Cursor the tester is refused (`:no-workdir`) and the CLI never runs.
3. `artifact-session-link-test/cursor-is-refused-where-its-allowlist-is-not-test`: a call with no `:workdir` is
   refused as `:no-workdir`, including when the session's config root is the JVM's working directory, where PR 1b's
   check let it run. The same session with that directory passed as `:workdir` is not refused. The refusal's
   message names the session's config root. The allowlist write is stubbed in that case, so the test writes nothing
   into the JVM's working directory.
4. Mutants T2, the `:no-workdir` clause removed, and T3, its message key swapped for `:elsewhere`'s: both killed.
5. `reviewer-test/test-split-review-refusal-skips-the-retry`: split 1 now runs without reporting its usage or a
   cost, as a cut stream does, before split 2 is refused, and the failed review's `:metrics` keep
   `:usage-unavailable?` and `:cost-unavailable?`. `split-review-failure-keeps-every-split-usage-marker-test`
   combines a measured split, a parsed split and a refused split that spent nothing, in six cases for the parsed
   split: usage unreported with its cost reported, only part of the cost reported, neither reported, exact usage
   with no cost reported, both reported, and no token count (`:tokens nil`) with no cost. In the last two no
   marker is set. No reviewer-level test sends a split with tokens and no cost through to `:metrics`; the failed
   result's markers reach `:metrics` the same way for every cause, which item 5's first test covers.
6. Mutants, all killed: the usage marker (UM1) or the cost marker (UM2) taken from the split the failure names; a
   split with no usage and no cost not counted as an unknown cost (UM3); the usage marker taken from the first split
   (UM4) or from unparsed splits only (UM5); the cost marker read from `:usage-unavailable?` (UM6) or the usage
   marker from `cost-unreported?` (UM7); a split's own `:cost-unavailable?` ignored (UM8); a split that used tokens
   and reported no cost not counted (UM9); a split that spent nothing counted when it reported no cost (UM10); a
   token count compared without checking that it is a number (UM11).
7. Every agent test namespace: 669 tests, 3326 assertions, 0 failures, with main merged in.

## Deployment Plan

No migration. The tester's agent CLI now starts in the task worktree:

1. Claude and OpenCode resolve relative reads and writes in the worktree.
2. Codex's writable sandbox moves from the JVM's working directory to the worktree, and Codex starts where the
   session wrote its `.codex/config.toml`. Whether Codex loads that file depends on its project-trust rules
   (`docs/configuration.md`), which this PR does not change.
3. Cursor runs the tester again when its session has an explicit worktree.
4. Under Cursor, every call that goes through the check without a `:workdir` is refused (`:no-workdir`). The
   releaser was already refused unless its worktree was the JVM's working directory.
5. A failed split review reports `:usage-unavailable?` or `:cost-unavailable?` in its `:metrics` when any split ran
   without reporting them; a split that used tokens and reported no cost marks the cost.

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
5. With a `:workdir`, the check and the CLI's start each resolve the same path, at different times. A directory
   swapped at that path between the two is a race this PR does not close; the no-`:workdir` case was a standing
   mismatch, which it does.
6. Calls that reach the LLM client without an agent session never go through the check, so this refusal does not
   cover them. One such path is the policy-pack semantic judge, which can run the run's Cursor client with no
   `:workdir` (issue #2937).
7. A review that succeeds still reports no usage markers, for one session or several, and the reviewer's
   enumeration retry and the planner's submission retry drop some of their spend or markers from the agent's
   metrics (issue #2945). This PR changes the failed split review only.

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
