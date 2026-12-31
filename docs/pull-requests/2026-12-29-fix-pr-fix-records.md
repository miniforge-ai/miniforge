<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the poller, monitor and controller record a PR's head and origin

## Overview

The PR poller, the PR monitor and the PR controller record three more facts about a pull request: whether its head
branch is in another repository, the commit a handler before this one pushed, and, for a PR the controller opened,
the last commit it pushed.

The fields have no reader yet. They are the first layer of a series: the next PR of the series, which changes how the
fix loop chooses the commit it starts from, reads them. Until that PR lands they are recorded and not read. If that
PR is dropped, these fields come out.

Part of the stack that replaces PR #2263. Targets main.

## Motivation

The fix loop's next change needs, for each PR it fixes, where the PR's head is and which commit is the head on
record. The poller has the first from gh, and the monitor and controller know the commits they pushed, but none of
them kept these facts.

## Changes in Detail

1. `pr-poller`: the PR list and the PR lookup ask gh for `isCrossRepository`. `normalize-pr` keeps it as
   `:pr/cross-repository?`, nil when gh gives none.
2. `schema/PrInfo`: `:pr/cross-repository?` is `[:maybe :boolean]`. A record is validated only as `normalize-pr`
   builds it, so any other value makes that poll's output unreadable (`:gh-output-unparseable`), as a missing URL
   does. No stored record is validated against this schema: the monitor saves watermarks and budgets, not PR records.
3. `monitor-loop-cycle/handle-batch!` handles a poll's actionable comments in turn, in the same order as before,
   through a reduce in place of a `mapv`. After a handler whose result passes `schema/succeeded?` and has a
   `:commit-sha` c, the following handlers get the record with c as `:pr/sha`; any other result leaves the record as
   it is. The cycle's `:results` are the handlers' results, in comment order, as before.
4. `monitor-handlers`: the `:handler/fix-failed` log data names the PR number and the comment id.
5. `controller`:
   1. `controller-state/record-head!` (new) records a commit as the controller's `:pr :pr/head-sha`; nil records
      nothing. `handle-ci-failure!` and `handle-review-feedback!` call it with a successful fix's `:commit-sha`, and
      `attempt-merge!` with `controller-state/pushed-head` of the merge outcome.
   2. `controller-state/pushed-head` (new): the commit an `attempt-merge` outcome pushed to the PR's branch, or nil.
      1. A rebase, ok with `:rebased? true`: its `:new-sha`. `branch-rebase/rebase-pr!` returns it after the push of
         the rebased commit succeeded and the worktree moved to it.
      2. A conflict resolution, ok with `:resolved? true`: its `:pushed-sha`, from
         `conflict-resolution/push-resolution!` after its push succeeded. With no `:pushed-sha`, nil.
      3. `dag/err :worktree-behind`: its `:new-sha`. `rebase-pr!` returns it when the push succeeded and the
         worktree could not move to the pushed commit, which origin has.
      4. Any other outcome, a merge, an enabled auto-merge, a failed push whose outcome is unknown, or any other
         `dag/err`, records nothing.

      `attempt-merge` has no other path that pushes the PR's branch: a merge goes through GitHub's merge request, and
      the rebase and the resolution each push once per call. The CLI's `github` catalog calls `attempt-merge` with
      no controller, so there is no record to keep.

Readers today: in src, nothing reads `:pr/cross-repository?`. The monitor's handlers
pass the record to `fix-loop/run-fix-loop`, which reads only `:pr/id` and `:pr/branch` and keeps the record in its
fix context, which nothing reads. The controller's `:pr/head-sha` is read once, by the `pr-opened` event in
`finalize-pr-creation!`, before any update. The controller's history is returned only in `run-lifecycle!`'s
`:failed` result, which no caller outside the component reads, and no schema validates it.

Two other readers of a PR's head take it from GitHub, not from these records:

1. `conflict-resolution/resolve-pr-conflicts!` checks a resolution's parents against its `pr`'s `:pr/head-sha`. Its
   one caller, `merge-orchestration/attempt-conflict-resolution!`, builds that `pr` from `gh pr view`
   (`merge/pr-info-from-gh`). The controller's `attempt-merge!` passes `merge/attempt-merge` only the PR number, so
   the controller's record does not reach it.
2. `review-scheduler/pr-needs-review?` reads `:pr/sha`. Its caller, the CLI's `pr review-monitor`, passes the records
   of its own `pr-poller/poll-open-prs` call. The records the monitor's handlers get, with a pushed commit as
   `:pr/sha`, do not reach it.

## Testing Plan

1. `pr-poller-test`:
   1. `test-a-polled-pr-says-where-its-head-is` (new): for a head in the repository, in a fork, and no answer, both
      the list and the lookup give `:pr/cross-repository?` false, true and nil.
   2. `test-a-pr-whose-head-place-is-not-a-boolean-fails-the-poll` (new): an `isCrossRepository` of `"no"` makes
      both the list and the lookup fail as `:gh-output-unparseable`.
2. `controller-test`:
   1. `test-the-controller-keeps-the-head-it-pushed-on-record` (new): after a CI fix, a review fix and a rebase that
      pushed, a conflict resolution that pushed, and a rebase pushed whose worktree was left behind, the record has the
      pushed commit as its head, and the next fix is given that record; after a failed CI fix, a failed rebase, a
      resolution with no pushed commit and a push whose outcome is unknown, the head stays as it was.
3. `monitor-batch-head-test` (new, run-cycle against a temporary miniforge home; at most 74 ms warm on the
   JVM, best of three, so a brick test):
   1. `test-each-handler-of-a-batch-gets-the-head-a-handler-before-it-pushed`: three change requests in one poll,
      with the handlers stubbed. When no handler returns a commit, when a failed handler returns one, and when a
      handler's `:success?` is the string `"true"`, every handler gets the record as polled. When the first pushes c1
      and the second c2, the handlers get abc123, c1 and c2. In every row the handlers run in comment order, only
      `:pr/sha` changes, and the cycle's `:results` are exactly the handlers' results in that order.
   2. `test-a-failed-fix-logs-its-pr-and-comment`: a change request whose fix fails logs `:handler/fix-failed` with
      the PR number and comment id.
4. Mutation check, 16 mutants, all killed: the `--json` field and the record key dropped; the schema loosened to
   `any?`; the monitor reading `:success?` by truthiness, passing a commit without success, not passing it, and
   reversing the results; the log ids dropped; each of the three `record-head!` calls dropped; a failed fix recorded;
   nil recorded; `pushed-head` dropping the resolution's commit or the `:worktree-behind` commit, and taking the
   `:new-sha` of any failed outcome. The restored tests pass.
5. The pr-lifecycle namespaces touched (`pr-poller-test`, `controller-test`, `monitor-loop-test`,
   `monitor-state-persistence-test`, `monitor-handlers-test`, `monitor-batch-head-test`) pass on the JVM and in
   Babashka.

## Size

207 reportable lines, under the 600-line budget: 55 source, 152 test. Three commits, of 193, 44 and 10 lines, and this
doc.

## Deployment Plan

No migration. Polled records gain a key; nothing reads it yet.

## Security Considerations

The PR records only; no reader, command or push changes.

## Related Issues/PRs

Part of the stack that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget. The
next PR of the series reads these fields.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
