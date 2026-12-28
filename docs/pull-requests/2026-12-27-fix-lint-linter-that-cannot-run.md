<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a linter that fails the same way on the base commit is reported as unable to run

## Overview

The `:lint` gate now tells a linter that cannot run on this host apart from one that reports findings. When a
file-scoped linter fails and its output names none of its files, the gate runs it over the base commit too. If that
run fails the same way, the gate's one error carries `:check/unfinished`, and no phase asks the implementer to fix it.

## Motivation

Dogfood run `da5b640c` (2026-12-27) ran on a host with no clj-kondo on `PATH` and no git credentials for stratum-lint's
git dependency. Its first implement turn cost 1,302,192 tokens. The `:lint` gate then denied with both linters' errors,
each worded by `:lint/failed`: "Fix every finding in its output". Implement started again, with a prompt that asked the
agent to fix them. No edit to the task's files installs a program or supplies a credential.

N4 §3.5.1 says a check that cannot run is a rule failure whose message names the execution failure, and that it is not
auto-repairable. The gate already marks a linter that timed out or never started with `:check/unfinished`. One whose
wrapper started and then exited non-zero, because the tool behind it is missing, was not marked.

## Changes in Detail

1. `lint/base.clj`:
   1. `outcome` now compares a second kind of failed run with the base: one that ended on its own, printed lines and
      names none of its files (`fileless-failure?`).
   2. `shared-failure?` is true when the base run also exits non-zero, names none of the files and prints each line of
      the head run at least as often. `outcome` then returns one error of `finding/cannot-run-kind`.
   3. Every other such run keeps the error it had: a base run that passes, prints other lines or did not end on its own,
      and a base that holds none of the files.
   4. When the base could not be read, because the export or a file's listing returned nothing, that error is marked
      `:check/from-failed-read`, as a finding's error already is. If the read did not finish, `git-change/checked` then
      reports the unfinished read alone, and no phase asks the implementer to fix the linter's output. This holds when
      only one file's listing returned nothing and the base run over the other files failed the same way. That run
      read part of the base, so `outcome` does not take it as showing the linter cannot run.
   5. `run-dirs` gives the names a run's directory may be printed under: as given, without a `/` at its end, and for
      a run on the host its real path.
   6. The findings branch of `outcome` moved to `finding-entries`, unchanged. `line-key` moved to Layer 0, and its regex
      moved to `finding.clj`. Without these moves `outcome` needs a fourth layer, and stratum-lint allows three.
2. `lint/finding.clj`:
   1. `cannot-run-kind` is `lint-kind` with `:exited` worded by `:lint/cannot-run` and counted as unfinished.
   2. `failure-key` reads a failure line without its run's directory, under each name `run-dirs` gives, and without any
      UUID. A name is taken out where a path names the directory, not where a longer name starts with it.
   3. `positioned-key` holds the finding match that `line-key` used to do itself.
3. `messages/en-US.edn`: the new `:lint/cannot-run`.
4. `base_test.clj` and `check_test.clj`: new tests, listed under Testing Plan.
5. `work/done/lint-linter-that-cannot-run.spec.edn`: the work spec this change carries out, filed as done.

The new message tells the operator that the check cannot run on this host and that it fails without the change too.
The operator then repairs the host, and does not read the linter's output as findings in the code.

### Decisions

1. The base run must print the head run's lines; failing is not enough. A linter may print findings without the path it
   was given, such as a bare file name. Its failed run then names none of its files. With old findings at the base and
   new ones at the head, the count of lines keeps the new findings a plain error.
2. Lines are compared without each run's own directory and without UUIDs. The head run happens in the checkout and the
   base run in an exported tree. In run `da5b640c`, babashka printed the task file's full path and a namespace named
   `user-<uuid>` when clj-kondo could not start. Compared unchanged, those lines never match, and the gate would miss
   the failure this change is for (Testing Plan, 3).
3. The directory is left out under its real path too. A program that asks where it runs is told the path with relative
   parts and symbolic links resolved: run in a directory reached through a link, babashka printed the link's target
   after `Location:`. A worktree path of `.` is such a directory. So is the export on macOS, where `mktemp -d` gives a
   path under `/var`, a link to `/private/var`. A relative name is never taken out of a line: `.` would take out every
   period. Nor is the root, which would take out every `/`. A name given with a `/` at its end loses it first, or the
   path after it would lose the `/` it starts with.
4. A name is taken out only when no letter, digit, `_` or `-` follows it. `/ws/app-tools` is a directory beside
   `/ws/app`, and both runs print it alike. Taken out of the head run's line alone, `/ws/app` would leave lines that
   no longer match.
5. Digits are not left out. A digit may be part of a name: `cannot load version2/interface` is not the base's
   `cannot load version1/interface`. `repository-outcome` compares a repository-wide linter's lines the same way.

## Testing Plan

1. `base-test`, `check-test` and `finding-test` pass: 45 tests, 181 assertions. The new tests cover these cases:
   1. The same failure at head and base gives one error with `:check/unfinished`. Its message holds the linter's
      output and its reason does not.
   2. A base run that prints another line, differs only in a digit, prints nothing, exits 0, timed out or was ended by
      a signal gives the plain error. So does a base that holds none of the files.
   3. A base whose listing git could not read, or whose tree could not be exported, gives the plain error marked
      `:check/from-failed-read`. So does a listing unread for one of two files, with the same failure at the base.
   4. Failures that differ only in each run's directory and UUID give `:check/unfinished`.
   5. So does a head run whose checkout is named `.` or by a symbolic link, and which prints the real path. With a
      checkout named `.`, lines that differ in a period give the plain error.
   6. So does a checkout named with a `/` at its end, and one at the root.
   7. So does a directory printed at the end of a line, before a period or before a quote. So do two runs that both
      name a directory beside the checkout whose name starts with the checkout's.
   8. A run that names one of its files, on either stream and with or without `./`, gets no base run and no export.
   9. One linter that cannot run and one with a new finding give both errors. Only the first is unfinished.
   10. Through the registered gate, with the base's listing of the file or the export timing out: the one error is
       `:lint-git-unfinished`. The same holds for two edited files when the listing of one times out.
2. Mutants, each caught by a failing test:
   1. `failure-key` keeps UUIDs.
   2. `failure-key` keeps the directory.
   3. `shared-failure?` accepts a base run that names a file.
   4. `shared-failure?` accepts a base run that passes.
   5. `outcome` leaves the plain error unmarked after a failed read.
   6. `run-dirs` gives no real path.
   7. `run-dirs` keeps a relative name.
   8. `run-dirs` makes the path absolute without resolving links.
   9. `run-dirs` keeps the `/` at the end of a name.
   10. `run-dirs` takes the root as a name.
   11. `outcome` takes a shared failure as its result after a failed read.
   12. `failure-key` takes a name out of a longer name that starts with it.
   13. `failure-key` reads a period after a name as part of a longer name.
3. The real gate, run on this branch's worktree on a Linux host with clj-kondo taken off `PATH`:
   1. With this change, the `:clj-kondo` error carries `:check/unfinished`, for the worktree's full path and for `.`.
   2. With `failure-key` returning each line unchanged, the same run gave an error without it.

## Known Limits

1. A failure whose output differs between two runs in another way keeps the plain error. Examples are a timing, a
   process id and a temp file's name.
2. A governed run whose context has no `:execution/capsule-workdir` keeps the capsule's directory in its lines. A
   failure that prints that directory keeps the plain error.
3. A capsule's directory is taken as the run was given it. A relative one, or one reached through a symbolic link
   inside the capsule, keeps the plain error.
4. `repository-outcome` is unchanged. A linter declared `:scope :repository` still has its lines compared unchanged.

## Deployment Plan

No config change. The change takes effect with the next run.

## Related Issues/PRs

1. [#3588](https://github.com/miniforge-ai/miniforge/pull/3588) held the work spec. It is closed in favour of this PR,
   which files the spec under `work/done/` with the comparison in Decisions, 2.
2. Dogfood run `3e390a29` wrote the first version of this change from that spec. It stopped in its verify phase on host
   test failures that this change does not cause. The comparison in Decisions, 2 and the layout of the tests were
   changed by hand in review.
3. `specs/normative/N4-policy-packs.md` §3.5.1.

## Checklist

1. [x] The gate still denies: a linter that cannot run is never a pass or a warning.
2. [x] A run that names one of its files gets the result it had before.
3. [x] The new wording is a catalog message, read through `messages/t`.
4. [x] The tests run no real linter and reach no network.
