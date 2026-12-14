<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): run the session check once per session, and stop on any result it returns

## Overview

PR 2b of 18 that replace PR #2263. Based on main, which has PR 2 (#2828, squash-merged as aa1dd3265). PR 2 added the
caller's check after each implementer session (`:execution/session-check-fn`). This PR fixes four ways that check could
be bypassed or ignored, found in PR #2828's review. The check now runs once per session, its result is passed on instead
of asked again, any non-nil result stops the turn, `false` included, a recovery session the check stops ends the turn
with the stop error, and the implement phase does not run its curator on a stopped turn. A stop after a failed LLM call
reports the stop, not the call's error. The implementer's session checkpoint is no longer written or read through a
link. Before PR 2, main had no caller check at all, so PR 2 on its own was not worse than main; no caller passes a check
until PR 7 (`fix/pr-fix-config-guard`).

## Motivation

PR #2828's review found four problems with the check PR 2 added:

1. The contract: `collect-session-artifact` read a result with `when-not`, so `false` let collection run git,
   while the rest of the implementer treated `false` as a stop (review thread 4892680047).
2. The implementer called the check after the session, again inside collection, and a third time when it
   normalized a recovery session, using only the first result. A refusal followed by nil let collection run git on
   a stopped turn; nil followed by a refusal lost the refusal (review thread 4892679974).
3. A recovery session the check refused could still return its artifact as a success (review thread 4892679927).
4. The implement phase ran its curator on the implementer's error. The curator runs git on the working tree and
   could promote what a stopped session left as a degraded success (review thread 4892679838).

This PR's review found that a stop after a recoverable failed call (`cli_error`, `adaptive_timeout`) reported the
failed call's message: the error response took the backend's message from `:llm-error` ahead of the stop's (review
thread 4893709422). And while PR #2828 was reviewed, a check of what miniforge itself writes into a worktree found
that the implementer's session checkpoint, `.miniforge/session-id`, was written with `spit`, which follows links.

## Changes in Detail

1. `implementer.collect/session-stop` documents the contract: nil goes on, anything else stops, `false` included,
   and callers call it once per session and pass the result on.
2. `collect-session-artifact` takes that result (`stop`) instead of calling the check, and collects nothing unless it is
   nil. `normalize-implementer-result` passes nil: `recover-implementer-submission` calls it only after the recovery's
   check returned nil. Main's #2929 gave `collect-session-artifact` a `call-succeeded?` argument; since PR 2 merged
   main, it takes both, `stop` first.
3. `implementer/invoke-with-llm` calls the check once after the primary session. The recovery session runs only
   when that result is nil.
4. `recover-implementer-submission` calls the check once after the recovery session. When it stops the turn, nothing is
   collected or normalized: a `::recovery-stopped?` sentinel carries the check's result, the recovery's answers and its
   spend, and `invoke-with-llm` returns the session-stopped error with that result. The recovery's max-turns branch,
   after the stop in the same `cond`, passes the check's result to collection too, so reordering the `cond` still
   collects nothing.
5. The session-stopped error carries `:implementer/stopped-by :session-check` in its data.
   `implement-result/session-stopped-in-result?` reads it, and the implement phase skips its curator for such a
   result, as it already does for a cancelled, cut or timed-out turn, and, since main's #2929, for a failed call
   that wrote nothing. `:implementer/cut-by` is not reused: it means
   the agent was cut before it finished, and `leave-implement` then retries the turn even when a gate denies its
   work. A stopped turn was not cut, and keeps the ordinary error handling.
6. The stopped error drops the failed call's message from `:llm-error`, as the max-turns error does, so its message
   is `:error/session-stopped`; the failed call's type and output stay in the error data. It drops the call's
   `:timeout` envelope too: after an `adaptive_timeout`, the phase read that envelope first and routed the stopped
   turn as a backend timeout, retried even when a gate denied its work (pre-push review).
7. `implementer.session/write-session-checkpoint!` writes nothing, and `read-session-checkpoint` reads nothing, when
   a link is on the checkpoint's path below the working directory (`artifact-session/linked-config?`, the check
   session setup uses for the agent CLI config files). In a repository that commits `.miniforge/` as a link, every
   implement session wrote its session id into the link's target: a file outside the worktree, or an untracked
   file elsewhere in the repository that fallback collection would take into the fix; a committed
   `.miniforge/session-id` link to a file had that file overwritten. Main has the same write. The session then
   starts without resuming.

## Testing Plan

1. `implementer-session-check-test`:
   1. `stopped-turn-reads-nothing-test` adds a check that returns `false`: nothing is collected, no recovery runs,
      and the error carries `false`.
   2. `the-check-runs-once-per-session-test`: a refusal then nil stops the turn after the primary session, with one
      call, nothing collected, and the stopped-by marker. Nil then a refusal stops it after the recovery session, with
      two calls and nothing collected after the recovery; the error carries the second result and the stopped-by marker.
   3. `a-stopped-recovery-that-submits-code-is-refused-test`: the recovery session submits a valid artifact and the
      check then stops it, once with a refusal and once with `false`. The result is the session-stopped error carrying
      that result, with no output; its tokens add both turns' (1 and 2), and its cost is the recovery's.
   4. `a-stop-after-a-failed-call-reports-the-stop-test`: a `cli_error` response, and an `adaptive_timeout` one with a
      `:stream-idle` envelope, each then stopped after the primary session and, separately, after the recovery session:
      the message is the stop's, the error data keeps the call's type, and holds no timeout.
   5. `a-stop-outranks-a-max-turns-cut-test`: a primary session cut at max turns and then stopped gives the stop
      error with no `:implementer/cut-by`; a recovery session cut at max turns and then stopped gives the stop error,
      with nothing collected after the recovery.
2. `implement-test/implement-does-not-curate-a-stopped-session-test`: the implementer returns a stopped error and
   the stubbed curator returns a file, standing for what the session left on disk. The curator is not called, the
   phase result is the implementer's error, and there is no degraded handoff and no code.
3. `collect-test` passes the new `stop` argument. `the-checkpoint-is-never-written-through-a-link-test`, in a repository
   that commits the link: `.miniforge/` linked to a directory in the repository, `.miniforge/` linked to an outside
   directory, and `.miniforge/session-id` linked to an outside file. No checkpoint is read, `git status --porcelain` is
   empty (the repository sets `core.excludesFile` to `/dev/null` before `git add`), the outside directory holds only its
   own file, and the outside file keeps its bytes.
4. Every agent and phase-software-factory test namespace, with PR 1b merged in: 1046 tests, 4705 assertions, 0 failures.
   After the review fixes: 1055 tests, 4828 assertions, 0 failures, with main merged in. After merging PR 2, which took
   main with #2929 and #2939: 1081 tests, 5005 assertions, 0 failures. After the pre-push review's fixes of that merge,
   with main merged in through 02c6ab190, which has PR 2 squash-merged as aa1dd3265 (#2828); this PR's own diff kept its
   patch-id: 1082 tests, 5000 assertions, 0 failures.
5. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), 10 mutants, all
   killed: `false` letting the turn go on (C1) or letting collection run (C1b); collection calling the check again (C2);
   a recovery the check stopped, with a refusal (C3) or with `false` (C3b), normalized as usual; the recovery's stop
   dropped (C4); a stopped recovery's sentinel used as the result (C7) or its spend left out (C8); the phase curating a
   stopped turn (C5); and `session-stopped-in-result?` never matching (C6). Pre-push review fixes, 4 mutants, all
   killed: the checkpoint written (P1) or read (P2) through a link; a stopped turn keeping the failed call's message
   (C9) or its timeout (C10). All 14 rerun after merging PR 2, all killed; C5 now drops `session-stopped?` from the
   phase's skip next to #2929's `wrote-nothing?`. Two more ran here for PR 2's refusal test
   (`cursor-refusal-terminal-test`), whose artifact session code this PR holds unchanged: `run-session` reading the
   session and the worktree after a refusal (N1), or the worktree alone (N1d), both killed. Pre-push review of the
   merge, 4 mutants, all killed: a primary max-turns cut (O1) or a recovery one (O2) ranked above the stop; a stopped
   recovery's cost left out (S1); a primary stop without the stopped-by marker (M1). A check called again on the path
   where nothing stops was not tested: it fails safe. All 20 rerun with main merged in through 02c6ab190, all killed.

## Deployment Plan

No migration. A caller whose check returns `false` now stops the turn. No caller passes a check before PR 7.

## Security Considerations

The check exists so that no git command reads a working tree whose git config a session may have changed: `git
status` runs the fsmonitor hook and the filters the config names. Before this PR a second call to the check, or a
curator run after a stopped turn, could run git on such a tree. Now the implementer runs git on a session's tree only
after that session's single check returned nil, and the implement phase's curator does not run on a stopped turn.
The session's role files are read and its config files restored before the check; neither runs git. The
checkpoint's link check and its write are not one step: a process the session left running can swap `.miniforge/`
for a link in between.

## Known Limits

1. Only the PR monitor's fix loop passes a session check (PR 7), and it calls the implementer directly. The workflow
   runner passes none, so its gates, its commit of the workspace at the phase boundary and its retries run git on
   the worktree as they do on main. If the workflow ever passes a check, those need the same guard.
2. A session that throws is not checked by the implementer. Nothing in the implementer runs git after it; the agent
   boundary turns the throw into an error result (for a recovery session, `invoke-with-llm`'s own `try+` does), and the
   fix loop compares the git config after every generation (PR 7). A check that throws is handled the same way: nothing
   is collected, but the error carries `:exception/class`, which the phase reads as a cut turn and retries even when a
   gate denies its work. The check has to return its refusal as a value.
3. The MCP context server still writes its cross-phase cache, `.miniforge/context-cache.edn`, and reads it back
   without checking for a link (`context-cache/save-cache!`, `read-cache-edn`), as on main. The follow-up after
   this stack is issue #2849.

## Related Issues/PRs

Part of a stack of 18 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR
budget. Each PR is based on the one before it; the code comes from PR #2263's head, 5cded3c14, with review fixes
added. This is PR 2b.

1. PR 0, `refactor/pr-fix-recovery-strata`: the hook's stratum autofix of submission_recovery.clj, alone.
2. PR 1, `fix/pr-fix-agent-config-files`: agent CLI config files restored byte for byte, never through a link.
3. PR 1b, `fix/pr-fix-cursor-launch-dir`: Cursor runs only where a session installed its allowlist; calls outside a
   session refuse it.
4. PR 1c, `fix/pr-fix-tester-workdir`: the tester's agent CLI starts in the task worktree.
5. PR 2, `fix/pr-fix-agent-role-files`: role files put back after a session; the caller's check after each session.
6. PR 2b, `fix/pr-fix-session-check-once`: the session check runs once per session and any result stops the turn; no
   curator for it (this PR).
7. PR 3, `fix/pr-fix-gates-and-head`: fix gates read the PR worktree; a session that moves HEAD is refused.
8. PR 4, `fix/pr-fix-push-by-id`: the checked fix commit is pushed by its id; host-side git refuses ext.
9. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
10. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
11. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session, before a later session and
    before the push.
12. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before the gates, staging, the commit and
    the gates' read of it.
13. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
14. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
15. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
16. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
17. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
18. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] New assertions fail on the base branch
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
