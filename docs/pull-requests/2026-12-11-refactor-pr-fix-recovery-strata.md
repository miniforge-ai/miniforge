<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(agent): stratum metadata and layer order for submission_recovery.clj

## Overview

The pre-commit hook's stratum autofix (`stratum-lint --fix`) applied to
`components/agent/src/ai/miniforge/agent/submission_recovery.clj`, and nothing else. No form is edited. This is the
first PR of the stack that replaces PR #2263; PR 1 (`fix/pr-fix-agent-config-files`, PR #2824) is based on it.

## Motivation

The file had no `^{:stratum N}` metadata, so the first edit to it arms the hook's whole-file autofix. PR #2824's fix
for review thread 4891741586 edits `run-recovery-session`, and the autofix churn of about 38 lines put PR #2824 at
619 of the 600-line PR budget. Landing the autofix alone keeps PR #2824 under 600, and lets this change be checked
as a move.

## Changes in Detail

1. `recoverable-error-types` gets `^{:stratum 0}` under a Layer 0 heading.
2. `run-recovery-session` moves from the end of the file to after `recoverable-error-types`, with
   `^{:stratum 0}`: it calls nothing else in the namespace.
3. `submission-retry?` gets `^{:stratum 1}` under a Layer 1 heading: it reads `recoverable-error-types`.
4. The blank line between the license header and `(ns` is removed by the autofix. This is the one changed line
   that is neither a move nor metadata; it is whitespace.

The four top-level forms (`ns` and the three definitions), with the metadata and the headings removed, are byte
for byte the same as on main (checked by splitting both files at each top-level form and comparing the sorted
lists).

## Testing Plan

1. Every agent test namespace on this branch alone: 645 tests, 3154 assertions, 0 failures.
2. Loading the file with `*warn-on-reflection*` on, after its dependencies, prints no warning, before or after the
   reorder. The namespace loads, so no form refers to one defined after it; `run-recovery-session` calls nothing
   else in the namespace.
3. clj-kondo on the file: no findings. `stratum-lint` on the file: no findings.

## Deployment Plan

No migration; no behavior change.

## Security Considerations

None; no form is edited.

## Known Limits

None.

## Related Issues/PRs

Part of a stack of 14 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
Each PR is based on the one before it. PRs 1 to 13 bring over the code of PR #2263's head, 5cded3c14; this PR, PR 0,
holds only the autofix PR 1 needs.

0. `refactor/pr-fix-recovery-strata`: the hook's stratum autofix of submission_recovery.clj, alone (this PR).
1. `fix/pr-fix-agent-config-files`: agent CLI config files restored byte for byte, never through a link.
2. `fix/pr-fix-agent-role-files`: role files put back after a session; the caller's check after each session.
3. `fix/pr-fix-gates-and-head`: fix gates read the PR worktree; a session that moves HEAD is refused.
4. `fix/pr-fix-push-by-id`: the checked fix commit is pushed by its id; host-side git refuses ext.
5. `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
6. `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
7. `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the commit and push.
8. `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
9. `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
10. `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
11. `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
12. `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
13. `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
