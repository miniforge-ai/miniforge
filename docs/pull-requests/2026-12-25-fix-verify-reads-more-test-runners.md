<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(verify): count tests from pytest, Jest, Vitest, Go and Maven

## Overview

Verify now counts the tests that pytest, Jest, Vitest, `go test` and Maven
report, as well as those of clojure.test and Cargo.

## Motivation

Verify passes a run only when it can count tests, and it could count only
clojure.test and Cargo. A passing pytest, Jest, Go or Maven run was marked
failed and sent back to implement, which had nothing to fix.

The rule itself stays: exit 0 alone does not pass. Verify now applies it too, so
it no longer rests on the `:tests-pass` gate alone. A run in which no test or
package passed fails, unless its runner reported nothing to test.

## Changes in Detail

1. `verify/runner_tally.clj` (new) holds a table of summary formats, Cargo's
   included, and adds up what they count. An entry can also match a line that
   says the run failed outside any test, such as Go's `[build failed]`, Maven's
   `BUILD FAILURE` or pytest's `INTERNALERROR>`. That line needs no summary, so
   it also catches a runner that stopped before it printed one.
2. `verify/output.clj` uses the table in place of `parse-cargo`. The output can
   hold several summaries. Any failure among them fails the run. The tests and
   failures they count are added up, and up to 20 failing clojure.test tests
   are named. A Clojure or Rust test can print another runner's output as data,
   before its own runner's summary. So when such a test ran, other runners'
   output counts only after the last whole clojure.test or Cargo summary that
   counts a test. So does a clojure.test failure that no clojure.test summary
   follows. A clojure.test summary does not count between a Cargo binary's
   `running N tests` and its summary. Another thread's lines can split a
   clojure.test summary in two. Verify joins it, if there are at most 500 such
   lines, and reads those lines after it. A run that failed outside any test
   lists the compile errors found anywhere in its output.
3. `go test -v` names each test, and verify counts those. Go also names a test
   as passed when `-run` matched none of its subtests. If nothing in the package
   ran, that test does not count.
   `go test` without `-v` prints no test counts, so verify counts packages. Its
   metrics name them apart from tests, and the `:tests-pass` gate
   (`gate/test.clj`) accepts either. Its message says only that `go test`
   reported ok for them, because some may have run no test. For a task reported
   already done, the gate still needs a counted test that passed. Its message
   tells a Go repository to use `-v`.
4. Tools such as Turborepo put a workspace's name before each line it prints.
   Verify takes the name off and reads each workspace's lines on their own, so
   workspaces that print at the same time are not mixed up. A workspace's Cargo
   or clojure.test summary counts wherever it is in the output.
5. The message for a run in which no test passed gives both likely causes: no
   test ran, or verify cannot read the output. It names the runners verify reads.
6. The user guide lists the runners, describes `:spec/test-command`, and says
   how to use any other runner.

## Behavior changes for Cargo and clojure.test

1. A Cargo run with a failed test, a crashed test binary or a doc test that did
   not build now fails in verify. It fails even when the command exits 0, as in
   `cargo test; true`, or retries after a crash.
2. A Cargo run that exits non-zero with no failed test says so and gives the
   exit code. Before, it reported "0 failure(s), 0 error(s)".
3. Cargo summaries printed in color are counted. Before, they counted as 0
   tests.
4. A clojure.test failure fails the run, and is reported, when the output also
   has a Cargo summary. Before, only Cargo's counts were read.
5. A clojure.test failure with no summary after it now fails three more kinds of
   run. One also prints "nothing to test". The second printed a Cargo summary
   before the failure. The third printed a clean clojure.test summary before it
   and exited 0.
6. When both Cargo and clojure.test ran, their tests are added up. Before, only
   Cargo's were counted.
7. A skipped pytest test whose reason says "nothing to test" no longer passes a
   run. Those words count only at the start of a line. Symbols such as `✓` and
   tags such as `[info]` can come first, in color or not. A quote or a bracket
   cannot.
8. A Cargo or clojure.test summary counts only at the start of a line, or
   behind a workspace's name. Before, Cargo's line and clojure.test's
   `Ran N tests` counted anywhere in a line. Cargo's line must also be
   complete, and so must both of clojure.test's, with nothing but other such
   lines between them. So prose that starts like a summary does not count. In a run with a whole
   clojure.test summary, a line that starts with a count of failures still
   fails the run, whatever follows it.
9. The `:pass-count` metric of a failing run leaves out the failures. Before,
   it held every test that ran. It is worked out for each summary on its own, so
   an error in one run does not take a pass from another.
   For clojure.test and pytest it is the fewest tests that passed. It is an
   estimate when clojure.test namespaces print their summaries at once.
   clojure.test counts failed assertions, and one test can have several. pytest
   counts a failed teardown apart from the test, which may have passed, failed
   or been skipped.
10. A run that says "No changed bricks" fails if a workspace in it printed
    something else and no summary. It fails if only workspaces say so, and a
    runner outside them skipped every test. It also fails if any runner reported
    an error, even when no test ran, as when a skipped test's teardown fails.
11. A run whose summaries count 0 tests now fails in verify. Before, verify said
    "All 0 test(s) passed", and only the `:tests-pass` gate failed the run. A
    workflow that left that gate out went on.

## Limits

1. The command verify runs is not changed. A pytest, Go or Maven repository
   still sets `:spec/test-command`.
2. `go test` without `-v` prints the same line for a package whose tests were
   all skipped. `go test -list` prints it without running any, and so can
   `go test -bench`. All three pass. A package whose `-fuzz` matched no target
   does not count, even if its other tests ran, because without `-v` nothing
   says that they did.
3. In `a; b`, a failure of `a` can be lost, because the exit code is that of
   `b`. Verify may not read `a`'s output, or may take it for text that a test
   of `b` printed. The user guide says to use `&&`.
4. A Cargo run that did not compile is not recognized when the command exits 0
   and an earlier `cargo test` in it passed.
5. A Vitest run that is set to ignore unhandled errors fails when it has one.
6. Failing tests are named in the summary only for clojure.test. For other
   runners the implementer gets the counts and the start and end of the output.
7. A workspace's name is recognized only in the forms `web:test:`,
   `packages/web test:` and `[@acme/ui]:`, so that a log label does not pass
   for one. Lines behind any other prefix are not read.
8. A line that a pytest, Jest, Vitest, Go or Maven test prints counts if all of
   it looks like a summary. So does a Cargo summary that any test prints, and
   so can a line in which Cargo or clojure.test names a failure. A test that
   prints a failure this way fails the run, even one that exits 0. Text that
   only quotes a summary does not count.
9. Verify reads stderr after stdout. A passing Clojure or Rust test that prints
   a clojure.test or another runner's failure to stderr therefore fails the run. So does one in a
   workspace that prints a failure line with a workspace's name in front.
10. pytest counts a test that passes and then fails in its teardown as one
    passed and one error. Verify counts it once, as failed. Under `--tb=no`
    pytest does not say where an error was, so there it counts as two tests, one
    of them passed. A file that pytest cannot collect counts as one test with an
    error. The run fails in each case.
11. A clojure.test summary does not count if another thread's text ends one of
    its lines, or more than 500 lines split it. Nor does it if a log line comes
    between it and another namespace's summary that is mixed with it. A passing run with no other
    summary then fails.
12. A Cargo test that runs Cargo itself can print the inner summary. What it
    prints after that is read as if no test printed it, so a failure there fails
    the run.
13. A Clojure run can print its summary between a Go test's skip and the
    package's `ok` line. Verify then also counts that package as passed. The
    verdict does not change, as it rests on the Clojure tests.
14. A Go test that skips itself after a subtest passed counts as skipped. A run
    with no other test fails.

## Testing Plan

1. `verify_test_runners_test.clj` covers passing, failing, broken, skipped and
   unreadable output for these runners, through verify and the `:tests-pass`
   gate, and output that mixes runners.
2. pytest 7.2 and Cargo were run through verify: passing, failing, skipped,
   colored, crashed, stopped early and with a hidden exit code. pytest was also
   run with errors in setup and teardown.
3. The Jest, Vitest, Go and Maven formats come from each project's reporter
   source. Those tools were not run.
4. Three sets of 40,000 random command lines over all these runners, with known
   outcomes, were compared with `main`. No failed run passes that `main` fails.
   The failed runs that pass on both are those of limit 3, and a clojure.test
   run that stopped early after a clean namespace. In one set, workspaces
   printed at the same time. There, 43 passing runs fail, all of them the
   workspace case of limit 9. In the other two, no passing run fails.
5. Reading time grows in line with the size of the output. Under Babashka, 10 MB
   of log lines before a pytest summary took 2.5 s, and 0.4 s on `main`. 5 MB
   from one workspace took 0.7 s, and 0.1 s on `main`. A loaded machine took up
   to five times as long.
6. Every runner, passing and failing, was run through the parser with a test
   that prints each other runner's output: 1,092 runs. No failed run passes. A
   passing run fails only when the test prints a failure as in limit 8.
7. A stricter set of 60,000 random runs checks the exact counts, not only the
   verdict. It mixes split summaries, errors in setup and teardown, skipped
   tests, workspaces, no-work lines, prose and counts in Cargo's form. All
   match. In a second set, tests also print other runners' failures. There, no
   failed run passes. Some passing runs fail and some counts are too high, each
   from a line that limit 8 or 9 describes. An earlier form of
   the first set finds mismatches in each of three earlier versions.

## Deployment Plan

None. The change takes effect with the next release.

## Related Issues/PRs

1. #2247 made the test gates fail a run that has no evidence of tests.
2. #2826 made a whole run pass only when its tests pass.

## Checklist

1. A passing run of each runner passes verify and the `:tests-pass` gate.
2. A run with no counted test fails verify, and still fails the gate.
3. The existing verify tests pass. Verify results that tests make by hand now
   carry `:pass-count`, as real ones do.
4. The user guide lists what verify reads.
