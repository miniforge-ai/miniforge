<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): run Cursor only where the session installed its allowlist

## Overview

PR 1b of 17 that replace PR #2263. Based on PR 1 (`fix/pr-fix-agent-config-files`). Cursor runs with `--force`, and
the only limit on its tools is the `.cursor/cli.json` allowlist in the directory it starts in. PR 1 refuses Cursor
when that file has a link on its path. This PR refuses it in every other case where the allowlist the session
installed is not the one Cursor would read. One check, `artifact-session/cursor-allowlist-refusal`, now takes the LLM
options a call is about to use, and every agent call that can run Cursor goes through it. PR 1c
(`fix/pr-fix-tester-workdir`) starts the tester in the task worktree, so that Cursor can run there again.

Behavior change for Cursor users: until PR 1c lands, the tester and the releaser are refused under Cursor unless
the task worktree is the JVM's working directory. The releaser stays refused after PR 1c (see Known Limits). Claude,
Codex and OpenCode are not affected.

## Motivation

PR #2824's review found two ways around PR 1's refusal, both already present on main:

1. A session with no explicit worktree installs the allowlist in its temporary directory, while the reviewer,
   planner and implementer start Cursor in the JVM's working directory, whose own `.cursor/cli.json` may be a link
   (review thread 4892594130).
2. Split reviews keep the first unparseable split as the combined result, so a later split's refusal was hidden and
   the enumeration retry ran Cursor again, outside any session (review thread 4892594215).

A search for other calls found three more that run Cursor without an installed allowlist: the enumeration retry of
a single-session review, the releaser, which never checked, and the curator's report.

## Changes in Detail

1. `cursor-allowlist-refusal` takes `[session llm-client opts]`, where `opts` are the options of the LLM call. For
   a Cursor client and a host session it installs the role's allowlist (`opts`' `:disallowed-tools`) and returns a
   refusal, a failed LLM response with an `:anomalies/conflict` anomaly, for one of three reasons
   (`:anomaly/data :reason`):
   1. `:missing`: no session, or a session with no config root (a call outside an artifact session).
   2. `:linked`: the allowlist has a link on its path (PR 1's case).
   3. `:elsewhere`: Cursor would start (`launch-dir`: the call's `:workdir`, else the JVM's working directory) in
      another directory than the session's config root. Both are compared as canonical paths, so the same directory
      reached through a link is not refused. The message names both directories and says to run the role with
      another backend, which holds for every role; it gives no worktree advice, since an explicit worktree helps
      only the roles that pass it as `:workdir`.

   A capsule session is not checked, as before: Cursor configs are host-only.
2. `write-cursor-permissions-for-session!` writes nothing for a session with no config root. Before, it fell back to
   the JVM's working directory and wrote `.cursor/cli.json` there.
3. The reviewer, implementer, planner and tester sessions and the submission retry pass the options they call the
   LLM with. The releaser's session now goes through the check too.
4. The enumeration retries, for a single-session review (`llm-response/recover-review-enumeration`) and for a split
   review (`reviewer/invoke-enumeration-retry-session`), run after the session has ended. They go through the check
   with no session, so under Cursor they return the refusal and never start it. So does the curator's report
   (`curator/evidence` `try-llm-chat`), whose caller falls back to its deterministic report.
5. `reviewer.combine/combine-normalized-review-results` returns a refused split, if any, ahead of an unparseable
   one, so the reviewer reports the refusal and skips the enumeration retry.
6. `llm/client-backend` returns nil for anything that is not an LLMClient, as `client-model` and
   `client-network-access?` already do. The check calls it for every client, including the stubs tests pass.

## Testing Plan

1. `artifact-session-link-test`:
   1. `cursor-is-refused-where-its-allowlist-is-not-test`: Cursor starting in another directory, or with no
      `:workdir`, is refused as `:elsewhere`, naming the file Cursor would read, and its message names the directory
      Cursor would start in and the session's. The worktree reached through a link, as the launch directory or as the
      config root, is not refused. No session, or a session with no config root, is refused as `:missing`, and
      nothing is written. Claude is not refused.
   2. `a-session-without-a-worktree-never-runs-cursor-test`: a session with no explicit worktree, whose working
      directory's `.cursor/cli.json` is a link to a file outside (the case review thread 4892594130 describes): the
      reviewer session returns the `:elsewhere` refusal and never calls the LLM. The check compares directories and
      never reads that file, so the assertions that catch a regression are the reason and the call count.
   3. `every-session-checks-the-options-it-calls-with-test`: the implementer, planner, tester, reviewer and
      releaser sessions and the submission retry each check the same `:workdir` and `:disallowed-tools` they then
      call the LLM with, and the disallowed tools are not empty for every role but the releaser, which has none.
   4. `calls-outside-a-session-never-run-cursor-test`: each enumeration retry and the curator's report, with a
      Cursor client, return no result and never call the LLM; the stubbed LLM returns a valid review, so a call
      that ran would show.
   5. `every-session-returns-the-refusal-test` covers the releaser as well, and
      `the-releaser-never-runs-cursor-through-a-linked-allowlist-test` covers both of its LLM calls, streamed and
      not, with a linked `cli.json`: the refusal, no LLM call, and the linked file unchanged (PR #2824 review thread
      4893231468).
   6. `cursor-is-refused-without-its-allowlist-test` covers the `:linked` reason with the new options and checks that
      the refusal names the linked file.
2. `reviewer-test`:
   1. `split-review-refusal-wins-test`: an unparseable split and a later refused split combine to the refusal.
   2. `test-split-review-refusal-skips-the-retry`: a split review whose first split is unparseable and whose
      second is refused fails with the refusal. The LLM is called once (the first split), and no check runs outside
      a session, so no retry ran. The stub refuses every check after the first, which relies on split sessions
      running one after another, as `invoke-reviewer-sessions` does with `mapv`.
3. Every agent and llm test namespace, and the three CLI test namespaces that call `llm/client-backend`: 1016 tests,
   5172 assertions, 0 failures. After the review fixes and PR 1's merge of main, the same namespaces again: 1019
   tests, 5190 assertions, 0 failures.
4. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), 16 mutants,
   all killed: `:elsewhere` never refused, by the no-worktree reviewer test and by the unit test (B1, B1b); the
   directories compared without resolving links, so the same directory through a link is refused (B2); `:missing`
   never returned (B3); the allowlist installed with no config root (B4); a refused split hidden by an unparseable
   one, by the combine test and by the split review (B5, B5b); the split and the single enumeration retries and the
   curator's report calling the LLM without the check (B6 to B8); the releaser unchecked, by the every-session test
   and by the linked-allowlist test (B9, B9b); `llm/client-backend` throwing on a non-client (B10); and the reviewer,
   the implementer and the releaser checking other options than they call the LLM with (B11 to B13).

## Deployment Plan

No migration. Under Cursor, a run that was refused reports why in its error. For `:elsewhere` the error names the
directory Cursor would start in and the session's directory, and says to run the role with another backend
(review thread 4893360502 on PR #2837). An explicit worktree moves Cursor's start directory only for the roles that pass
their session's worktree as `:workdir`: the implementer, planner and reviewer and the submission retry. PR 1c
makes the tester one of them; the releaser stays refused (Known Limits). The reviewer's enumeration retry no
longer runs under Cursor, so a review that does not parse fails instead of being asked again.

## Security Considerations

The check runs just before each Cursor call, so a process that changes `.cursor/cli.json` between the check and
Cursor's read is not seen (PR 1 has the same window). In the default local mode the session runs with the user's
own rights, so the allowlist narrows what Cursor does; it does not contain it.

## Known Limits

1. The releaser stays refused under Cursor (`:elsewhere`) until a later change gives the release path a worktree
   session and passes that worktree as the releaser's `:workdir`, as PR 1c does for the tester. Its context, built
   by `release_publish/build-publish-context`, has no `:execution/worktree-path`, so its session's config root is a
   temporary directory, and `invoke-releaser-session` passes no `:workdir`, so Cursor would start in the JVM's
   working directory. Moving it into the worktree has a risk to handle first: `prepare-release` stages `:all` right
   after the metadata step, so a file the releaser writes there, such as `.miniforge/release.edn`, would be
   committed into the PR unless it is gitignored. This stack adds the releaser's check but does not move its
   working directory.
2. Until PR 1c lands, the tester is refused under Cursor unless the task worktree is the JVM's working directory.

## Follow-ups

These call the configured LLM client outside any artifact session, so with a Cursor backend they would run Cursor
with `--force` in the JVM's working directory and no allowlist. They are on main already, and are left to separate
work that puts the check in the llm component's Cursor path:

1. CLI `scan` (`bases/cli/.../commands/scan.clj`) and `web/github.clj`.
2. `workflow_recommender/llm.clj`.
3. `deliberation_lab/adapter.clj`.
4. gate `policy_pack.clj` and `policy_pack/judge.clj`.
5. operator `llm_improvement_generator.clj` and `llm_pattern_detector.clj`.
6. `policy_calibration/runner.clj`.
7. `tui_views/interface.clj`.
8. Governed mode. A capsule session is exempt from the check because Cursor's configs are host-only, and the
   capsule's MCP config writes no `.cursor/cli.json`. But nothing in production has read the capsule exec-fn the
   workflow builds (`:execution/exec-fn`) since #439, and the CLI builds its LLM client with no exec-fn, so
   governed mode starts Cursor on the host with `--force` and no installed allowlist. This is confirmed, is on main
   too, and is being fixed on `fix/governed-cli-fail-closed`, which refuses to start any agent CLI on the host in
   a governed run. This stack does not change capsule handling.

## Related Issues/PRs

Part of a stack of 17 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR
budget. Each PR is based on the one before it; the code comes from PR #2263's head, 5cded3c14, with review fixes
added. This is PR 1b.

1. PR 0, `refactor/pr-fix-recovery-strata`: the hook's stratum autofix of submission_recovery.clj, alone.
2. PR 1, `fix/pr-fix-agent-config-files`: agent CLI config files restored byte for byte, never through a link.
3. PR 1b, `fix/pr-fix-cursor-launch-dir`: Cursor runs only where a session installed its allowlist; calls outside a
   session refuse it (this PR).
4. PR 1c, `fix/pr-fix-tester-workdir`: the tester's agent CLI starts in the task worktree.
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
