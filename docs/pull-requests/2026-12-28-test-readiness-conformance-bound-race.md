<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(agent-environment): the bounded-call test no longer races the per-check bound

## Overview

`test-a-port-whose-read-never-returns-fails-within-the-bounds`, in agent-environment's
`readiness_conformance_test.clj`, failed once in CI on code the PR did not change. It ran one readiness suite in
which every read and sleep never returns, with the suite's per-check bound, `fx/check-answer-ms`, set to 500 ms.
Two of its checks were expected to end at their own call bound, 200 ms after the check acquires its environment.
The 500 ms bound runs from the check's start, before the acquire. When the acquire and the wake-ups around the
interrupt took more than about 300 ms, the 500 ms bound ended the check first. The check still failed, as
expected, but its detail had no `:answer`, so the assertion failed.

The test now runs two suites, one per bound, so neither depends on how long an acquire takes. A second test in
the file had the same nested bounds with more margin; it no longer sets the per-check bound. Test code only.

## Motivation

1. The failure, from the first attempt of #3438's Test job (run 51984862996), at
   `readiness_conformance_test.clj:234`: expected `[:check/failed :conformance/no-answer]`, actual
   `[:check/failed nil]`. The second attempt passed.
2. The cause, traced in `conformance.clj`:
   1. `run-readiness` runs each check through `answered-in`, bounded by `fx/check-answer-ms` from the check's
      start. A check that has not answered by then fails with the detail `{:no-answer-ms 500}`, which has no
      `:answer`.
   2. `observe-bounded` and `check-bounded` first acquire an environment, then make one call through `bounded`,
      which allows `fx/short-budget-ms` and `fx/slack-ms`: 100 and 100 ms in this test. A call still running then
      is interrupted, and the check fails with `:answer :conformance/no-answer`. That is what the test asserts.
   3. Both bounds are wall-clock waits on separate threads. The call bound wins only while the acquire, the
      interrupt and the thread wake-ups fit in the remaining 300 ms. On a loaded runner they did not. The
      `nil` in the failure is the missing `:answer`.
3. Production code is unaffected. There, `fx/check-answer-ms` is 600000 ms and the call bound is 1100 ms.

## Changes in Detail

All in `components/agent-environment/test/ai/miniforge/agent_environment/readiness_conformance_test.clj`.

1. New helper `hung-when-cut-short`: a `:fake/wait!` for calls that take `takes-ms`. A wait that long or longer
   returns at once. A shorter one, a call cut short by its budget, waits until its thread is interrupted.
2. `test-a-port-whose-read-never-returns-fails-within-the-bounds` runs two suites:
   1. Call bound: the fake's reads take 101 ms (`:fake/observe-ms`), with `hung-when-cut-short` at 101 ms. Only
      a call given the 100 ms short budget never returns: the bounded read, and the bounded check's `sleep 20`.
      Every other read and check is given longer and returns at once, so no check needs the per-check bound,
      which keeps its default (600000 ms). `suite-within` still bounds the suite at 10 s. It asserts the two
      bounded checks fail with `:answer :conformance/no-answer`.
   2. Per-check bound: the setup as before, a 500 ms per-check bound and every read hung. It asserts the judge
      and port checks fail with `{:no-answer-ms 500}` and every environment is released. Those checks never
      return, so the 500 ms bound always ends them. The two call-bound assertions moved to the first suite.
3. `test-a-port-that-ignores-its-budget-fails-each-check-that-had-to-interrupt-it` no longer sets
   `fx/check-answer-ms` to 5000. Every call in it is bounded and ends at its own bound, so no check needs the
   per-check bound; `suite-within` still bounds each suite at 20 s. Its judge check makes two judge calls of 1100
   ms each, and it took up to 3.9 s of those 5 s in the samples below.
4. The other tests in the file were checked for the same dependence. None has one bound inside another that it
   needs to fire first:
   1. Tests whose bounded call never returns reach that bound every time:
      `test-a-check-that-never-returns-fails-the-interrupt-check-at-its-bound`, the cleanup assertions of
      `test-a-deprovision-that-never-returns-fails-each-check-at-the-cleanup-bound`, and
      `test-a-suite-without-a-run-count-that-sees-fails-the-uid-check`, whose checks fail on either path.
   2. Tests that use a latch or an injected clock do not wait on time:
      `test-a-provider-whose-read-or-check-overruns-a-short-budget-fails`,
      `test-a-check-that-starts-late-within-its-budget-passes-the-interrupt-check` and
      `test-the-interrupt-waits-until-the-check-is-seen-running`.
   3. Four waits cover a call that returns at once or after a 100 ms sleep, with 900 ms or more of margin. They
      are unchanged:
      1. `test-within-answers-or-interrupts-at-its-bound`: 1000 ms bounds.
      2. `test-a-check-that-does-not-time-out-at-its-budget-fails-the-bounded-check`: the 1100 ms call bound.
      3. The bounded check's answer in the cleanup-bound test: the 1100 ms call bound.
      4. `test-an-interrupt-that-proves-nothing-in-flight-fails-the-interrupt-check`: a 1000 ms thread join.

## Testing Plan

1. How the samples were taken:
   1. Each sample set is one JVM. It loads the test namespace once and runs one test var N times in a loop. It
      records each run's pass or fail, and the elapsed time of every `fx/within` call. main's copy of the test is
      loaded from a file; the changed copy comes from the classpath.
   2. Load samples ran in one exclusive reservation, with `-XX:ActiveProcessorCount=2`. 80 or 160 threads spun
      in the same JVM on the host's 10 cores.
   3. Delay samples ran in one focused reservation, with `MINIFORGE_JVM_FOCUSED_CPUS=0`. A redefined `fx/acquire`
      slept before each acquire, standing in for a slow runner.
2. Mutants, loaded in memory against the changed test (nothing on disk changes):
   1. B1: `bounded` calls without a bound.
   2. B2: `answered-in` runs the check without a bound.
3. The test namespace once, and clj-kondo and stratum-lint on the changed file.

### Results

1. Under load, 50 runs each: main's test and the changed test passed every run, at 80 and at 160 spinning
   threads. Spinning threads did not reproduce the CI failure on this host. The per-check time of main's
   `observe-bounded` and `check-bounded` was 205 to 322 ms, medians 220 to 223, against the 500 ms bound.
2. With each acquire delayed, main's test failed from a 250 ms delay: 0 of 10 runs at 150 ms, 2 of 10 at 250 ms,
   10 of 10 at 300 ms and 50 of 50 at 350 ms. The first failing run at each delay shows the CI failure, actual
   `[:check/failed nil]`: at 250 ms on line 234 alone, as in CI, and from 300 ms on lines 233 and 234. The changed
   test passed 50 of 50 runs at 350 ms and 10 of 10 at 1000 ms. Its first suite adds about 0.5 s to the test.
3. `test-a-port-that-ignores-its-budget-fails-each-check-that-had-to-interrupt-it`, 30 runs each at 80 spinning
   threads: main's copy passed 30 of 30, and its judge check took 2216 to 3858 ms of its 5000 ms bound. The
   changed copy passed 30 of 30, and its judge check took 2220 to 3589 ms with no per-check bound.
4. Mutants: B1 fails the call-bound suite, and B2 fails the per-check suite. With both restored, the test passes.
5. `readiness-conformance-test`: 21 tests, 49 assertions, 0 failures. clj-kondo: no errors or warnings.
   Stratum-lint on the changed file passes, and its autofix changed nothing.

## Deployment Plan

Nothing to deploy. The change is in test code.

## Related Issues/PRs

1. #3438's Test job, first attempt (run 51984862996), where the failure appeared.
2. Test placement: most of this namespace's tests take 100 ms or more, which `frameworks/polylith` places under
   `projects/<name>/test`. Moving it also needs `ledger_faults.clj`, a helper in the component's test directory,
   on the project's test classpath. That belongs with the separate work that moves slow tests to projects, not
   here.

## Checklist

- [x] Cause traced to the two nested wall-clock bounds
- [x] Each bound tested in its own suite
- [x] Neighbouring tests checked for the same dependence
- [x] Before and after samples
- [x] Mutants for both bounds
- [ ] Copilot review
