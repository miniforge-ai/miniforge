<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the DAG's combined output and a local child's acquisition keep the run's deadline

## Overview

PR #3338, which this PR is stacked on, bounds the runs a DAG starts by
their parent's deadline (N11 §2.2). Copilot's review of #3338 found two
steps that run outside that bound. Both are on main, not made by #3338,
so they are fixed here:

1. A successful DAG merges its leaf tasks' branches
   (`dag-combined-output/combine!`) and lands the merge in the run's
   checkout (`execution-dag/apply-dag-success` through `land!`). Both
   ran git with no bound. Now both run their git steps under the run's
   deadline (`merge-git/*deadline-ms*`), as a multi-parent task's merge
   does since #3338.
2. `runner-environment/acquire-execution-environment!` passed
   `:deadline-ms` to the executor only for a governed run. A local child
   with an inherited deadline acquired its worktree with none. Now the
   deadline goes to the executor whenever the run has one. A run with
   no deadline acquires as before.

Copilot's review of this PR found that the landing, now under the
deadline, could stop part-way. `git apply --check` passing does not make
the apply after it all or nothing: the deadline can end it, or a write
can fail, after it has written some files. The landing now records the
paths it changes before the apply and puts them back when the apply
fails. A path it cannot put back is named in the anomaly, and the
landing does not report success. A failure to make or delete its
temporary patch file no longer throws out of `land!`.

Its review of fb81b1443e found two gaps in that restore (threads
5061787496 and 5061787520). It now records the directories above each
path too. It removes what the apply made, deepest first, before it
writes anything back, so directories the apply made go. And it reads
and writes nothing through a link.

Its review of 5f5af20d0e found three more (threads 5062576884,
5062576919 and 5062576945). `path-state` now checks the directories
above a path one at a time, from the shallowest, reading only each
one's kind, and stops at the first that is not a real directory. A read
that fails gives `:unreadable`: the restore leaves that path as it is,
goes on with the rest, and returns it. A directory's permissions are
recorded, and set again once what is under it is back. A directory that
is still one is kept, not removed and made again.

Copilot's review of #3338's c723e4ebaa found a third step on main
outside the bound (thread 5063647825 on #3338). A paused run's wait,
`await-resume!` from PR #3328, slept a whole `:pause-poll-interval-ms`
between deadline checks, so a paused run, top-level or a DAG task's,
could end a poll past its deadline. Each sleep is now cut to the time
left.

The same review found that a verify the deadline ended reported a count
of failed tests; #3338 fixes that for its `:deadline-passed?` results.
A verify that an interrupt ended, in the wait for a slot or during the
tests, had the same gap on main, and its `:interrupted?` result now
gives its own message too.

Its reviews of aa323c07d2 and 7b2c2cc3af found four more gaps in the
restore (threads 5067955468, 5067955500, 5068326765 and 5068326801):

1. `kind-of` reads a path's attributes once, without following a link.
   Only a path that is not there is `:absent`. A read that fails
   otherwise, the path's own or a directory's above it, gives
   `:unreadable`.
2. `clear!` leaves a path recorded as `:unreadable`, since nothing can
   write that state back.
3. A restored file is made with only its owner's permissions, by the
   call that opens it, and its bytes are written through that channel.
   Its recorded permissions are set after.
4. A restored directory is made with only its owner's permissions. It
   gets its recorded ones once what is under it is back, as before.

A write that finds something at its path by then fails and writes over
nothing, and the restore names that path.

Its review of 92b1666438 found two more (threads 5071499739 and
5071499780):

1. An interrupted apply returns with the thread's interrupt flag set
   (`subprocess/run-bounded`), and the channel `write-new-file!` writes
   through closes on an interrupted thread. So the restore made each
   missing file and then failed to write it, and named it. `restore!`
   now runs with the flag clear and sets it again after, only when it
   was set (`dag-landing-state/uninterrupted`).
2. The one-task probes in `land!` ran with their own 60 s timeout, not
   the run's deadline, so a landing could run past it by a probe's
   timeout. Each probe's timeout is now cut to the time left before
   `merge-git/*deadline-ms*`, less `run-bounded`'s wait for git's output
   after a stop. With no time left, the probe does not start, and the
   landing is not counted as one task's.

The same review asked whether a writer could swap a directory above a
recorded path for a link between the restore's check and its write.
Nothing but miniforge writes the run's checkout while it lands. A
capsule has no writable mount of it: the plans miniforge builds carry
only the read-only session mount, and a Kubernetes task pod only
`emptyDir` volumes. A local run's task already runs with the user's
permissions, so a swap gains it nothing. `land!`'s docstring states
that assumption.

Its review of 9a79f67b89 found one more (thread 5072052895).
`merge-git/run-git` reads git's output as UTF-8, so the `--raw -z`
listing gives a file name that is not UTF-8 with U+FFFD in place of its
bytes. The snapshot then recorded another path while the patch changed
the real file, so a stopped apply left that file changed and named
nothing. `land!` now refuses combined changes that name a path holding
U+FFFD (`unreadable-path`), before the `--check` and the apply, and
leaves the checkout as it was. A name that really holds U+FFFD is
refused too, as its listing reads the same.

Its review of bb415c0638 found two more (threads 5073102459 and
5073102531). `permit!` now reads what a path holds only when its
recorded state is a directory with permissions, so the restore reads no
file's bytes a second time. `own-state` keeps a link's target as the
Path read from the link, not a string, so `write-state!` writes the
target back as read, byte for byte, when it is not UTF-8.

## Motivation

A git step that hangs, in the combined merge or its landing, held the
parent run past its deadline, and so did a local child's worktree
acquisition. #3338 binds the deadline for the merges a task needs before
it starts. The combined output's merge and landing run after the DAG
finishes, outside that binding.

## Changes in Detail

1. `dag-combined-output/combine!` binds `merge-git/*deadline-ms*` to
   its context's `[:execution/time-limit :deadline-ms]` around
   `dag-merge/merge-parent-branches!`.
2. `execution-dag/apply-dag-success` binds it to the run's deadline
   around `dag-combined/land-combined!`.
3. `land!` writes its patch to a temporary file
   (`git diff --output=<file>`) and applies it from that file
   (`with-patch-file`, which deletes the file after). Before, it read the
   patch as bytes (`:out-enc :bytes`) and gave it to `git apply` on
   stdin (`:in`). Those are `clojure.java.shell/sh` options:
   `merge-git/run-git` under a deadline runs git through
   `subprocess/run-bounded`, which takes git's arguments only. The
   `run-git` and `*deadline-ms*` docstrings say so.
4. `dag-landing-snapshot` and `dag-landing-state` (both new):
   `snapshot` records the state of each path, and of each directory
   above one, before the apply: a file's bytes and POSIX permissions, a
   link's target, a directory and its POSIX permissions, or absent.
   `path-state` reads a path without following a link, and only through
   real directories, checked one at a time from the shallowest by kind
   alone (`blocking-ancestor`): a path under a link reads as
   `:beyond-link`, and one whose read fails as `:unreadable`. `restore!` first removes what
   each path holds that it did not, deepest first (`clear!`), so a
   directory the apply made is empty when it goes. A link is removed,
   not its target, and nothing beyond a link is touched. Then it writes
   each missing path, shallowest first, so its directories are back
   before it (`write-state!`). A write fails, and writes nothing, when
   something is at the path by then, a link included. Then each
   directory gets its recorded permissions, deepest first (`permit!`).
   A directory recorded as one that is still one is kept, whatever its
   permissions now. An `:unreadable` path is neither removed nor
   written. It returns the
   paths that do not hold their recorded state or cannot be read. It
   runs in-process, with no git step, so a passed deadline does not stop
   it.
5. `land!` snapshots the diff's paths after `git apply --check` and
   before the apply. When the apply fails, it restores them;
   `partial-landing` returns the apply's anomaly, or, when a path could
   not be put back, a `:fault` anomaly with the catalog text
   `:dag/combined-landing-partial` naming those paths, the paths under
   `:combined/partial-paths`. `git diff --raw` now runs with `-z`, so a
   path with a tab, a quote or a non-ASCII character is read as the file
   it names, not quoted (`raw-entries`). `with-patch-file` returns the
   landing's anomaly when the file cannot be made, and keeps the
   landing's result when the file cannot be deleted.
6. `acquire-execution-environment!` adds `:deadline-ms` to the
   env-config whenever the run has a deadline, in either mode. A
   top-level local run has none, so its acquisition is unchanged. On
   main the worktree executor does not read `:deadline-ms`; PR #3352
   makes worktree provisioning end by it.
7. This is a behavior change for a local run that has a deadline, and
   it reverses a test of #3328's. `runner-time-limit-test`'s
   `a-worktree-gets-no-deadline-test` checked that a local run's
   worktree gets no `:deadline-ms` even when the run has one. It is now
   `test-a-worktree-gets-the-runs-deadline-only-when-the-run-has-one`:
   with a deadline, the worktree's env-config carries it; with none, it
   has no `:deadline-ms`.
8. `runner-iteration/await-resume!` sleeps each pause poll for at most
   the time left before the run's deadline (`time-limit/bound-wait-ms`),
   so a paused run leaves its wait at the deadline, not at the next
   poll. A run with no deadline polls as before.
9. `verify/output.clj`: `verify-failure-message` gives an
   `:interrupted?` result's own message, as it does for a timeout or a
   passed deadline, not a count of failed tests.
10. `dag-landing-state`: `kind-of` reads with
    `Files/readAttributes` and `NOFOLLOW_LINKS`, and only a
    `NoSuchFileException` gives `:absent`. `path-state` turns any
    IOException, from `blocking-ancestor` too, into `:unreadable`.
    `write-new-file!` makes a file with `CREATE_NEW` and
    `owner-only-file` (`rw-------`) as a file attribute, and writes
    through the channel that call opens. `write-state!` makes a
    directory with `Files/createDirectory` and `owner-only-dir`
    (`rwx------`). On Windows, which has no POSIX permissions, neither
    gets an attribute. `dag-landing-snapshot/clear!` skips a path whose
    recorded kind is `:unreadable`.
11. `dag-landing-state/uninterrupted` calls a function with the thread's
    interrupt flag clear, and sets it again after when it was set.
    `restore!` runs in it.
12. `dag-one-task/probe-timeout-ms` gives each probe
    `:dag/one-task-git-timeout-ms`, cut under `merge-git/*deadline-ms*`
    to the time left less `release-executor/drain-grace-ms`, newly on
    the release-executor interface. `git-output` starts no git when that
    leaves no time. `git-output` moves to Layer 1 and `verified-tree?` to
    Layer 2.
13. `dag-combined-output/unreadable-path` is the `:unsupported` anomaly,
    with the new `:dag/combined-unreadable-path` message and
    `:combined/unreadable-paths`, when a listed path holds U+FFFD.
    `land!` checks it with `submodule-change`, before the `--check`, the
    snapshot and the apply. The one-task probes read no file names, so
    the listing is the only place a name from git becomes a path.
14. `dag-landing-snapshot/permit!` checks that the recorded state is a
    directory with permissions before it calls `path-state`, which
    reads a file's bytes.
15. `dag-landing-state/own-state` records a link's `:target` as the
    Path `fs/read-link` returns, and `write-state!` passes it to
    `fs/create-sym-link` unchanged.

### Known limit

A verify that a cancel stopped before its tests ran (`unless-run-ended`'s
run-stopped branch, from main) still reports "Tests failed: 0
failure(s), 1 error(s)": its result carries no flag that
`verify-failure-message` could match. The cancel's message is in the
test output.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL` set to a file).

1. `dag-combined-output-deadline-integration-test` (new, project test:
   it merges real branches). With a deadline an hour away, two leaves
   merge and both files land. With a passed deadline, the merge's git
   steps do not run and the output is not ready. With a merged output
   and a passed deadline, nothing lands and the run fails.
2. `runner-time-limit-test`,
   `test-a-worktree-gets-the-runs-deadline-only-when-the-run-has-one`:
   a local acquisition with a deadline gives the worktree's env-config
   that deadline, and one with none gives it no `:deadline-ms`.
3. `dag-combined-output-deadline-integration-test`, a landing stopped
   part-way: an apply that rewrote README.md before it stopped leaves
   README.md as it was; one that created a file leaves no file; one
   that made a directory with files where README.md was returns the
   anomaly naming README.md, not success. The added file's name is not
   ASCII, so the diff without `-z` would quote it.
4. `dag-landing-snapshot-test` (new): rewritten, re-moded, deleted,
   re-pointed and added paths come back; directories made where a file
   was go, and the file comes back; a directory replaced with a link to
   one outside the checkout, or with a file, comes back with its files,
   and nothing outside is written or removed; a link that cannot be
   removed is named with the paths under it, and nothing is written
   through it; a path left as it was is not written again; a path that
   cannot be put back is returned while the others come back; a file is
   not written through a link left where it goes.
   `dag-combined-output-test` (new, component): `-z` entries with a tab
   and a quote in a path, a patch file that cannot be made or deleted,
   and `partial-landing`.
5. The namespaces these changes reach: `dag-combined-output-integration-test`
   (every landing case, now through the patch file),
   `dag-merge-deadline-integration-test`, `runner-environment-test`,
   `acquisition-deadline-test`, `run-deadline-inheritance-test`,
   `runner-preparation-test`, `resume-restore-test`,
   `runner-environment-runtime-config-test`,
   `runner-environment-selection-failure-test` and
   `merge-parent-branches-integration-test`.
6. Mutants, each must be caught: `combine!` without the deadline, the
   landing without it, `git apply --check` reading the patch on stdin,
   the deadline passed only for a governed run, and `:deadline-ms` added
   with no deadline. For the restore: `restore!` putting nothing back,
   rewriting a path left as it was, or keeping snapshot order;
   `restore-path!` dropping the permissions; `path-state` following a
   link; `raw-entries` and `land!` reading the diff without `-z`;
   `with-patch-file` letting a create failure throw; `partial-landing`
   ignoring the paths not put back; and `land!` not restoring.
7. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results:

1. The 12 namespaces of items 1 to 3 ran 90 tests with 311 assertions,
   0 failures and 0 errors. The two new project tests take 1.6 s and
   1.9 s; they merge real branches, which is why they are under
   `projects/miniforge/test`. The worktree test takes 3 ms.
2. Each mutant was caught: `combine!` without the deadline, 2
   failures; the landing without it, 3; `git apply --check` on stdin, 3
   (it fails before the deadline too, since `run-bounded` passes no
   stdin); the deadline only for a governed run, 1; `:deadline-ms` with
   no deadline, 1.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.

After the restore for Copilot's review of this PR:

1. `dag-landing-snapshot-test`, `dag-combined-output-test`,
   `runner-time-limit-test`, `runner-environment-test`,
   `run-deadline-inheritance-test` and `runner-preparation-test` pass, 3
   runs of 3. The new component tests take 9.8 ms or less warm, best of
   three. In `projects/miniforge`,
   `dag-combined-output-deadline-integration-test` and
   `dag-combined-output-integration-test` pass, 3 runs of 3.
2. Each restore mutant was caught: `restore!` putting nothing back, 8
   failed assertions; rewriting a path left as it was, 1; snapshot
   order, 2; no permissions, 1; following a link, 1; `raw-entries`
   without `-z`, 1; a create failure that throws, 1; `partial-landing`
   ignoring what was not put back, 2 in the component tests and 2 in
   the project tests; `land!` not restoring, 5; `land!` without `-z`, 2.
   With each restored, 0 failures.

After the restore fixes for the review of fb81b1443e:

1. `dag-landing-snapshot-test` and `dag-combined-output-test` pass, 3
   runs of 3. The snapshot test takes 59.9 ms warm, best of three, and
   the link-write test 1.2 ms. In `projects/miniforge`,
   `dag-combined-output-deadline-integration-test` and
   `dag-combined-output-integration-test` pass, 3 runs of 3.
2. Each mutant was caught: `restore!` putting nothing back, 13 failed
   assertions; `clear!` removing a path left as it was, 1; removing
   beyond a link, 2; removing shallowest first, 3; writing deepest
   first, 6; recording no directories above the paths, 11; reading a
   link above as absent, 1; reading through any directory above, 3; no
   permissions, 2; `own-state` following a link, 2; reading a directory
   as other, 12; writing through an existing link, 2. In the project
   tests: `land!` not restoring, 5; without `-z`, 2; `partial-landing`
   ignoring what was not put back, 2. With each restored, 0 failures.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.

After the restore fixes for the review of 5f5af20d0e:

1. `dag-landing-snapshot-test` and `dag-combined-output-test` pass, 3
   runs of 3. The new tests take 4.2 ms or less warm, best of three:
   `test-a-restore-reads-nothing-beyond-a-link-above-a-path`,
   `test-a-failed-read-leaves-its-path-and-the-rest-come-back`,
   `test-a-directory-comes-back-with-its-permissions` and
   `test-a-directory-that-is-still-one-is-kept-not-made-again`. In
   `projects/miniforge`, `dag-combined-output-deadline-integration-test`
   and `dag-combined-output-integration-test` pass, 3 runs of 3.
2. Each new mutant was caught: the directories above probed in one chunk
   through `own-state`, 2 failed assertions; a failed read thrown out of
   the restore, 3; `clear!` removing an unreadable path, 2; an unreadable
   path counted as restored, 1; directories recorded without
   permissions, 2; no permissions pass, 5; `clear!` removing a directory
   that is still one, 1. The earlier mutants were caught again, and so
   were the three project mutants. With each restored, 0 failures.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.

For the paused run's wait:

1. `runner-time-limit-test`'s new
   `test-a-paused-runs-wait-ends-at-the-deadline-not-the-next-poll`
   pauses a run with 50 ms left and a 10 s pause poll, and checks that
   it fails with its timeout within 5 s. Warm, best of three, it takes
   60 ms. It, `runner-iteration-control-test` and `stop-signal-test` pass
   3 runs of 3.
2. The mutant sleeping the whole poll interval was caught, 1 failure.
   Restored, 0 failures.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.

For an interrupted verify:

1. `verify-test`'s new `test-an-interrupted-verify-names-the-interrupt`
   gives `enter-verify` a test run that an interrupt ended, and checks
   that the phase's error is the interrupt's message. It takes under
   0.3 ms. It, `verify-test-run-slot-test` and `verify-interrupt-test`
   pass 3 runs of 3.
2. The mutant leaving `:interrupted?` out of the message branch was
   caught, 1 failure. Restored, 0 failures.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.

For the restore's fourth review:

1. `dag-landing-snapshot-test` has five new tests: a path recorded as
   unreadable is kept once it can be read; a failed read, the path's own
   or a directory's above it, is recorded as unreadable, not absent; a
   restored file is `rw-------`, with its bytes, when its recorded
   permissions are set; a restored directory is `rwx------` when the
   file inside it is written; and a path that appears before its write
   is not written over, and is named. Each takes under 10 ms warm. The
   permission tests skip when run as root, as the earlier ones do. With
   `dag-combined-output-test`, they pass 3 runs of 3.
2. Each mutant was caught: `clear!` removing a path recorded as
   unreadable, 3 failures; `kind-of` reading with the fs predicates, 4;
   an ancestor's failed read not caught, 1; a file made `rw-r--r--`, 1;
   a file written over what is there (`CREATE` and `TRUNCATE_EXISTING`),
   4; a directory made `rwxr-xr-x`, 1. With each restored, 0 failures.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.

For the review of 92b1666438:

1. `dag-landing-snapshot-test`'s new
   `test-a-landing-stopped-by-an-interrupt-is-put-back` interrupts the
   thread, then restores a rewritten, a deleted and an added file. Each
   comes back, the restore names none, and the thread is still
   interrupted. `test-a-restore-leaves-a-thread-that-was-not-interrupted-so`
   checks that a restore leaves a clean thread clean.
2. `dag-one-task-test`'s new
   `test-a-probe-gets-only-the-time-left-before-the-runs-deadline` fixes
   the clock and checks each probe's timeout: with 10 s left, 10 s less
   the drain wait; with no more than the drain wait left, no probe
   starts and the landing is not one task's; with a deadline further
   off, the configured timeout. Each new test takes under 5 ms warm.
   The interrupt tests read each flag outside `is`, which clears a
   pending interrupt.
3. Each mutant was caught: the interrupt flag not cleared, 2 failures;
   the flag set again on every thread, 1; the flag not set again, 1;
   `restore!` not run with the flag clear, 2; the probe ignoring the
   deadline, 2; no time kept for the drain wait, 2; a probe given 1 ms
   past the deadline, 1; a probe started with no time left, 1. With
   each restored, 0 failures. `snapshot` has no such wrapper: on JDK 21
   `Files/readAllBytes` reads through a channel an interrupt does not
   close, and with one there, removing it changed no test result.
4. clj-kondo: 0 errors, 0 warnings.

For the review of 9a79f67b89:

1. `dag-combined-output-deadline-integration-test`'s new
   `test-a-listed-name-holding-u-fffd-is-refused-before-anything-lands`
   rewrites the `--raw` listing's name of a file the landing adds, as
   git's output read as UTF-8 names a Latin-1 file name. APFS cannot
   hold a name that is not UTF-8, so the test stubs the listing instead
   of making such a file. The landing is refused naming that path, no
   `git apply` runs, and the checkout is as it was. With
   `dag-combined-output-integration-test`, the 37 tests pass with 0
   failures and 0 errors over three runs.
2. Each mutant was caught: `unreadable-path` left out of `land!`,
   5 failures; its predicate inverted, 46. With each restored, 0
   failures.
3. clj-kondo: 0 errors, 0 warnings.

For the review of bb415c0638:

1. `dag-landing-snapshot-test`'s new
   `test-permit-reads-what-a-path-holds-only-for-a-recorded-directory`
   records each path `path-state` reads while `permit!` runs over a
   snapshot of a file, a link and a directory. Only the directory is
   read, and it gets its permissions back. It takes 5 ms warm.
2. The new `dag-landing-snapshot-integration-test` makes a link whose
   target holds byte 0xff with `/bin/sh`, re-points it, restores it,
   and reads the target's bytes back with `readlink` and `od`, so no
   step turns the target into a Java string. It runs two shell
   processes, so it is in projects/miniforge/test, not the workflow
   component. With `dag-landing-snapshot-test`,
   `verify-settle-deadline-integration-test`,
   `dag-combined-output-deadline-integration-test`,
   `dag-combined-output-integration-test` and
   `dag-merge-deadline-integration-test`, the 61 tests pass with 0
   failures and 0 errors over three runs.
3. Each mutant was caught: `permit!` reading the path before it checks
   the recorded kind, 1 failure; the link target kept as a string, 1.
   With each restored, 0 failures.
4. clj-kondo: 0 errors, 0 warnings.

### Size

This PR is 1106 reportable lines against main, over the 600-line
budget. It was 1055 before the review of bb415c0638, whose two restore
fixes and their tests add 51. It was 1020 before the review of 9a79f67b89, whose refusal of a
name holding U+FFFD and its test add 35. It was 891 before the
review of 92b1666438. Its restore fix for
an interrupted apply adds 48, and the probes' deadline 81, each with its
tests. It was 757 before the reviews of aa323c07d2 and 7b2c2cc3af,
whose four restore fixes and their tests add 134. It was 724 before the
review of #3338's c723e4ebaa. A paused
run's wait that ends at the deadline adds 17, and a verify that names
its interrupt adds 16, each with its test. It was 606 before the review
of 5f5af20d0e. The restore's fixes
for that review add 118: directories checked one at a time, a read
that fails, directory permissions, and their tests. It was 505 before
the review of fb81b1443e, whose fixes added 101: the directories above
each path, no read or write through a link, and their tests. They fix
the restore this PR adds, so they stay with it.

MINIFORGE_PR_BUDGET_OVERRIDE: review fixes to the landing and its restore this PR adds, and their tests

## Deployment Plan

No configuration change. #3338 has merged, so this PR targets main. A
run with no deadline behaves as before.

## Related Issues/PRs

1. PR #3338: bounds a DAG's task runs by the parent's deadline. Its
   review threads on `dag_sub_workflow.clj` found both gaps.
2. PR #3328: gives a governed run its deadline (N11 §2.2).
3. PR #3352: ends worktree provisioning by env-config's `:deadline-ms`.
4. N11 §2.2, Capsule Boundaries, Time.

## Checklist

1. [x] Tests for each change, with mutants.
2. [x] clj-kondo and stratum lint pass on the changed files.
3. [x] Two catalog keys added, `:dag/combined-landing-partial` and
   `:dag/combined-unreadable-path`; the deadline refusal reuses
   `:dag.merge/git-deadline-passed`.
4. [ ] CI green.
5. [ ] Copilot review addressed.
