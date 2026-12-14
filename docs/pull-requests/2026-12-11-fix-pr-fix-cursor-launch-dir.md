<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): run Cursor only where the session installed its allowlist

## Overview

PR 1b of 17 that replace PR #2263. Based on main, which holds PR 1 (`fix/pr-fix-agent-config-files`, #2824, merged
as 95f76ec09). Cursor runs with `--force`, and
the only limit on its tools is the `.cursor/cli.json` allowlist in the directory it starts in. PR 1 refuses Cursor
when that file has a link on its path. This PR refuses it in every other case where the allowlist the session
installed is not the one Cursor would read. One check, `artifact-session/cursor-allowlist-refusal`, now takes the LLM
options a call is about to use, and every agent call that can run Cursor goes through it. PR 1c
(`fix/pr-fix-tester-workdir`) starts the tester in the task worktree, so that Cursor can run there again. It also
keeps PR 1's cleanup from following the config root itself out of the worktree, and makes a refusal terminal: a
refused session returns the refusal, never an artifact or changed file already in the worktree.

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

PR #2824's review thread 4893640139 found that PR 1's cleanup checks for links only below the config root. A
default session's root is its temporary directory. Swapped for a link to a directory holding a regular
`.cursor/cli.json`, it sent the cleanup there, and the cleanup deleted that file, since the session had recorded none
before. A worktree root swapped the same way had the same exposure. The fix does not fit under PR #2824's 600-line
budget, so it is here.

PR #2824's review thread 4905494061 found that a refusal could still come back as a usable result. Cursor never ran,
but `run-session` still read the session's MCP artifact and the worktree's `.miniforge/<role>.edn` files, and the
implementer still collected the worktree's changed files as its fallback. `normalize-llm-result` counts any of them
as usable even when the response failed, so an old `.miniforge/plan.edn`, `verify.edn` or changed file was returned
as the role's result. The implement phase's curator, which runs after any implementer error, also collected the
working tree after a refused turn and could promote it. This fix is here for the same budget reason.

This PR's review thread 4907306444 found the same loss one step later. When the implementer's first turn ran and its
submission-recovery session was refused, because `.cursor/cli.json` became a link between the two sessions, the
recovery produced no artifact. `recover-implementer-submission` then returned its no-artifact sentinel, the turn's
error was built from the first turn without the refusal's type, and the curator collected the working tree.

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
7. `create-session!` records where the config root leads (`readers/path-identity`: its real path and file key, the
   device and inode). `cleanup-session!` reads it again (`config-root-moved?`). When the root was moved, replaced
   or swapped for a link since the session started, it touches no config file, prints why on stderr
   (`:artifact-session/config-root-moved`) and returns a `:conflict` anomaly. The session directory is still
   deleted without following links, except when it is the moved root, a default session's: then a link or an
   empty directory there is removed and any other directory is left, since it is no longer the session's. That
   check runs whether or not the session wrote a config file. A
   worktree given through a link records the link's target, so it keeps working. A session with no recorded
   identity counts as moved while its root can be read. The real path alone would miss a root replaced by
   another directory at the same path; the file key alone would miss a swap on a file system without file keys.
8. A refusal is terminal before every read that could turn it into a result. `run-session` returns only the refusal:
   it reads neither the session's outputs nor the worktree's role files, and prints no "no artifact found" warning.
   The implementer skips its working-tree fallback (`collect-session-artifact`), and so does its
   submission-recovery turn (`normalize-implementer-result`) when that turn's own session is refused. The implement
   curator returns a refused implementer result as is, before it collects any file. `allowlist-refused?` moves to
   `artifact-session.readers`, which `run-session` already reads through, and keeps its artifact-session name as an
   alias. It also recognizes an agent result built from the refusal, where `result-boundary/error-response` keeps
   the type under `:data`. Neither submission retry runs after a refused first turn: both need content or a
   `cli_error` or `adaptive_timeout` type.
9. A recovery turn refused after an allowed first turn stays a refusal. `recover-implementer-submission` returns
   the refused result instead of its no-artifact sentinel, so `invoke-with-llm` builds the turn's error from it: the
   error keeps the refusal's type, and the curator returns it without collecting. The first turn's tokens and cost
   are still added to the totals; the refused turn spent nothing, so the cost is not marked incomplete.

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
   7. `cleanup-leaves-a-moved-config-root-alone-test`: a default session's root swapped for a link to a directory
      holding a regular `.cursor/cli.json`: the file keeps its bytes, cleanup returns the refusal, and the link is
      deleted without being followed. A default session's root and a worktree, each replaced by another directory
      at the same path with its own `cli.json`: the file keeps its bytes and cleanup returns the refusal. A
      default session that wrote no config file, its root replaced the same way: cleanup returns nil and the
      file keeps its bytes. A worktree given through a link has its config files removed as usual. A session with no
      recorded identity
      touches nothing. The link tests' helper `cleanup-through!` now builds its session with `create-session!`
      and asserts that cleanup returns nil, so those tests reach the link checks past the new one.
   8. `cursor-refusal-terminal-test/a-refused-role-returns-the-refusal-test` runs the planner, the tester and the
      implementer through `core/invoke` in a real session on a git worktree whose `.cursor/cli.json` links outside
      it. The worktree already holds a valid `.miniforge/plan.edn`, a valid `.miniforge/verify.edn`, or a
      `.miniforge/implement.edn` and a changed file. Each role returns the refusal, with no Cursor call, and the
      implement curator, given the implementer's result and the same worktree, returns that result unchanged.
   9. `cursor-refusal-terminal-test/run-session-reads-nothing-after-a-refusal-test` calls `run-session` directly
      with a refused body, an explicit worktree that has no role file, and an outputs reader that would return an
      artifact. The reader is never called, the result has no artifact, and no "no artifact found" warning is
      emitted. `a-refused-recovery-turn-collects-no-files-test` calls `normalize-implementer-result` with a refusal
      on a git worktree holding a new file: the result has no artifact and no artifact source.
2. `reviewer-test/test-split-review-refusal-skips-the-retry`: a split review whose first split is unparseable and
   whose second is refused fails with the refusal. The LLM is called once (the first split), and no check runs outside
      a session, so no retry ran. The stub refuses every check after the first, which relies on split sessions
      running one after another, as `invoke-reviewer-sessions` does with `mapv`.
3. `usage-unavailable-marker-test/a-recovery-turn-with-no-artifact-adds-its-spend-test` runs the implementer's two
   turns, the first an allowed turn with prose and no artifact, the second refused. The result is the refusal, its
   tokens and cost are the first turn's, its cost is not marked incomplete, and the implement curator returns it
   unchanged. The curator's own refusal check is tested on a worktree with a changed file in item 1.8; here it gets a
   path that does not exist, which a collection would have reached. The token and cost assertions also hold without
   the fix, where the first turn's error carries the same spend; they check that the fix keeps that spend. The
   refusal and curator assertions are the ones that fail without it (mutant N7).
4. Every agent and llm test namespace, and the three CLI test namespaces that call `llm/client-backend`: 1016 tests,
   5172 assertions, 0 failures. After the review fixes and PR 1's merge of main, the same namespaces again: 1019
   tests, 5190 assertions, 0 failures. After the config-root check and the terminal refusal: 1023 tests, 5228
   assertions, with main merged
   in; 4 fail, all in llm's `network_probe_proxy_test`, and fail the same way on main (611477651), where #2873 put
   http-kit 2.9.0 on the dev classpath; with http-kit 2.8.0 they pass (issue #2921). After the refused-recovery fix
   and the removal of `split-review-refusal-wins-test` as redundant, to keep this PR within 600 lines: its mutant
   (B5) is killed by `test-split-review-refusal-skips-the-retry` alone, rerun after the removal: 1022 tests, 5232
   assertions, with main merged in; 4 fail, all in llm's `network_probe_proxy_test`, and fail the same way on main
   (611477651), where #2873 put http-kit 2.9.0 on the dev classpath; with http-kit 2.8.0 they pass (issue #2921).
5. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), 15 mutants,
   all killed: `:elsewhere` never refused, by the no-worktree reviewer test and by the unit test (B1, B1b); the
   directories compared without resolving links, so the same directory through a link is refused (B2); `:missing`
   never returned (B3); the allowlist installed with no config root (B4); a refused split hidden by an unparseable
   one, by `test-split-review-refusal-skips-the-retry` (B5); the split and the single enumeration retries and the
   curator's report calling the LLM without the check (B6 to B8); the releaser unchecked, by the every-session test
   and by the linked-allowlist test (B9, B9b); `llm/client-backend` throwing on a non-client (B10); and the reviewer,
   the implementer and the releaser checking other options than they call the LLM with (B11 to B13).
   Terminal refusal, 7 mutants, all killed: `run-session` reading the session and the worktree after a refusal (N1);
   the implementer falling back to worktree files after a refusal (N2); the curator collecting files for a refused
   implementer result (N3); `run-session` reading the session's outputs (N4) or warning that no artifact was found
   (N5) after a refusal; the recovery turn collecting files after its session was refused (N6); a refused recovery turn
   returned as the no-artifact sentinel, so the turn's error lost the refusal (N7).
   Config-root check, 7 mutants, 6 killed: cleanup ignoring a moved root (K1); a session with no recorded identity
   counted as unmoved (K2); a worktree given through a link counted as moved, from comparing the recorded real path
   with the path as given (K3); the identity without its file key (K5); a moved session directory deleted with its
   contents (K6), or checked only when the session wrote a config file (K7). K4, the identity keeping the path as
   given instead of its real path, survives: the file key alone sees every swap these tests make, and the real path
   matters only on a file system without file keys, which this host does not have.

## Deployment Plan

No migration. Under Cursor, a run that was refused reports why in its error. For `:elsewhere` the error names the
directory Cursor would start in and the session's directory, and says to run the role with another backend
(review thread 4893360502 on PR #2837). An explicit worktree moves Cursor's start directory only for the roles that pass
their session's worktree as `:workdir`: the implementer, planner and reviewer and the submission retry. PR 1c
makes the tester one of them; the releaser stays refused (Known Limits). The reviewer's enumeration retry no
longer runs under Cursor, so a review that does not parse fails instead of being asked again. After a refusal the
implement phase gets the refusal as the implementer's error and retries it within its iteration budget, as it does
other implementer errors. Before, its curator collected the worktree: it promoted any changed files there as the
turn's work, or, with none, ended the phase with `:curator/no-files-written`.

## Security Considerations

The check runs just before each Cursor call, so a process that changes `.cursor/cli.json` between the check and
Cursor's read is not seen (PR 1 has the same window). Likewise the config root's identity is read once at cleanup:
a process the session left running can swap the root between that read and the cleanup's writes. Setup has the same
window: the identity is recorded when the session is created, before setup writes the config files, and a process
left by an earlier session can swap the root in between. The same holds for the allowlist write at the start of
each session body (`write-cursor-permissions-for-session!`, called by `cursor-allowlist-refusal`): it checks for
links below the root, not the root's identity, so a root swapped after setup has the allowlist merged into the
`cli.json` it then holds, and cleanup leaves that file as it is. In the default local mode the session runs with the
user's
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
3. A worktree that does not exist when the session starts has no recorded identity, so its cleanup leaves the config
   files the session wrote there and says so.
4. The check compares the root with the session's own start. A session started after the swap takes the swapped
   root as its worktree, as it takes any worktree given through a link, and writes and cleans its config files
   there.
5. The session wrappers (`with-artifact-session`, `with-readonly-session`, `with-session`) call cleanup in a `finally`
   and drop its result, so the refusal reaches the operator only on stderr.
6. A refusal is terminal for the agent's result, not for callers that read the worktree itself. The merge-resolution
   loop (`workflow/merge_resolution.clj`) checks the conflicted paths for markers after each attempt and commits
   when none remain, and the phase-boundary persist (`persist-workspace-at-phase-boundary!`) commits the worktree
   after every phase. Both see the worktree as the refused turn left it, unchanged, as they would after a turn that
   wrote nothing; a refused turn still counts as a merge-resolution attempt. This PR does not change either.
7. The implementer writes `.miniforge/session-id` in its working directory after the agent returns
   (`write-session-checkpoint!`), with no check of the config root. It is not reached after a refusal, which has
   no session id. This is on main and is not changed here.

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
