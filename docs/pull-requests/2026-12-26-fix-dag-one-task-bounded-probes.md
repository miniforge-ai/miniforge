<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the one-task check's git probes run within a deadline

## Overview

When a DAG's combined work lands in the run's checkout, `dag-one-task/verified-tree?` asks git three questions:
is the checkout clean at the base commit (`status`), does the index hide a file (`ls-files -v`), and is the
landing commit one task's implement work (`log`). Each ran through `dag-merge-git/run-git`, which is
`clojure.java.shell/sh` with no deadline. This PR runs each probe with `release-executor/run-bounded` within a
configured deadline, with the hooks directory's hooks off, without the calling repository's git variables, and
with optional locks off. A probe past its deadline counts as no, like any git that fails. An interrupt propagates.
After Copilot's review, the check also gives no when this process's environment holds a repository variable, which
`land!`'s git inherits and the probes' does not, and when the repository has a replacement ref.

## Motivation

A git that never ends (a lock wait, a stalled filesystem, a checkout filter) held the DAG's landing, and the run,
until something else stopped it. The answer the probes give only decides whether a local run may skip verify for
work that is all one task's (`:execution/dag-one-task?`, read by `execution-lifecycle`). No is always safe: the
run verifies the work again. So a probe that cannot answer in time gives no.

## Changes in Detail

1. `components/workflow/src/ai/miniforge/workflow/dag_one_task.clj`, `git-output`:
   1. Runs `git -C <worktree>`, then `pr-lifecycle/hooks-disabled-git-args`, then the probe's arguments, as
      `run-git` did, through `release-executor/run-bounded`.
   2. `:env (release-executor/local-git-env)`: a git hook exports GIT_DIR and GIT_WORK_TREE, and a git that
      inherits them reads the hook's repository instead.
   3. `:extra-env {"GIT_OPTIONAL_LOCKS" "0"}`: `status` does not write the refreshed index, which would run a
      post-index-change hook.
   4. `:timeout-ms` is `:dag/one-task-git-timeout-ms`.
   5. Nil when git exits non-zero, runs past the deadline or cannot start, so `verified-tree?` is false.
   6. When the thread's interrupt flag is set after the call, it throws InterruptedException. `run-bounded`
      sets the flag for an interrupt, and an interrupt during its cleanup after the deadline sets it on the
      timed-out result too. An Error or an interrupt thrown from the call is rethrown
      (`resource-cleanup/fatal-cause`).
   7. The namespace no longer requires `dag-merge-git`. The probe arguments, `clean-commit`, `hides-file?` and
      `verified-tree?` are unchanged.
2. New `components/workflow/src/ai/miniforge/workflow/dag_one_task_config.clj` and
   `components/workflow/resources/config/workflow/dag/one-task-probes.edn`: the deadline,
   `:dag/one-task-git-timeout-ms 60000`, checked against the malli schema `Probes` (a whole number from 1 to
   `Integer/MAX_VALUE`, required) when the namespace loads. A missing key or a bad value throws then, not at a
   probe. It follows `pr-lifecycle/bounded-git-config`, except that the key has no default: the file is the only
   place it is set. The upper bound matters because `run-bounded` adds the deadline to the current time after git
   starts. With a value near `Long/MAX_VALUE` that sum overflows and throws, and the git it started is not
   stopped. Copilot's review of #3365 found this in that PR's probe deadlines, which take the same cap.
3. `components/workflow/deps.edn` adds `ai.miniforge/release-executor`. workflow already reaches it through
   pr-lifecycle, which requires `release-executor.interface`. No release-executor namespace, in src or test,
   requires a workflow namespace, so this adds no brick cycle; `poly check` passes (Results).
   `components/release-executor/deps.edn` drops its `ai.miniforge/workflow` entry, which no release-executor
   namespace used and which, with the line above, made the two deps.edn files name each other. The component
   classpaths of release-executor, pr-lifecycle and phase-software-factory (`clojure -Spath -A:test`) are the same
   before and after: release-executor still reaches workflow through dag-executor → agent → reliability →
   observer, whose `observer.core` requires `workflow.interface`. That chain is outside this PR.
4. `projects/miniforge/test/ai/miniforge/workflow/dag_combined_output_integration_test.clj`,
   `a-git-that-cannot-tell-lands-without-the-mark-test`: its stub that makes one probe's git fail now wraps
   `release-executor/run-bounded` instead of `dag-merge-git/run-git`, which the probes no longer call. Against
   this PR's code the old stub failed nothing, so all three cases failed. The test's cases and expectations are
   unchanged.
5. After Copilot's review of 728fbb6534, `verified-tree?` gives false in two more cases:
   1. This process's environment (`process-env`, new: `System/getenv`, a function so tests can supply one) holds
      one of `release-executor/repository-env-vars`. The probes run without them (item 1.2), while `land!` runs
      git through `dag-merge-git/run-git`, which inherits this process's environment. With GIT_NO_REPLACE_OBJECTS,
      GIT_REPLACE_REF_BASE or GIT_DIR set, the probes and the landing could read different objects or
      repositories. Before this PR both ran through `run-git` with the same environment. This is checked first,
      so no probe runs.
   2. `git for-each-ref --count=1 refs/replace/` (`replace-refs-args`, new) lists a ref or fails. With a
      replacement ref for the landing commit, the probes read the replacement's phase trailers and `land!` its
      tree, which is not the tree the task's checks ran on. The probes and `land!` read the same namespace,
      since item 5.1 leaves GIT_REPLACE_REF_BASE out of both. This part is on main too, before this PR.

## Testing Plan

1. New `components/workflow/test/ai/miniforge/workflow/dag_one_task_test.clj`, with `run-bounded` stubbed:
   1. `test-each-probe-runs-bounded-without-the-hook-s-repository`: each probe's argv is git in the worktree,
      hooks off, then its own arguments; its options carry the local git environment, GIT_OPTIONAL_LOCKS=0 and the
      configured deadline.
   2. `test-a-probe-git-cannot-answer-counts-as-no`: each of the three probes past its deadline, exiting non-zero
      with output that would otherwise pass, or unable to start gives false, with no interrupt.
   3. `test-an-interrupt-during-a-probe-propagates`: a probe that returns interrupted, that times out with the
      flag set, or that throws InterruptedException ends in InterruptedException with the flag set.
   4. `test-work-the-checks-did-not-see-is-not-one-task`: a change, a hidden index entry or another phase's
      commit gives false; when the tasks changed nothing, two probes run and it is true.
   5. `test-an-error-or-a-wrapped-fatal-cause-propagates`, after Copilot's review: a probe that throws an Error, an
      Error wrapped in an exception, or an InterruptedException wrapped in one rethrows that same cause
      (`identical?`), and sets the thread's flag only for the interrupt, as `environment_release_test`'s
      `release-preserves-critical-cause-and-interruption` checks.
   6. After Copilot's review of 728fbb6534: `test-a-repository-variable-in-the-environment-is-not-one-task`
      (GIT_NO_REPLACE_OBJECTS, GIT_REPLACE_REF_BASE or GIT_DIR in the environment gives false, and no probe runs),
      and a replacement ref case in `test-work-the-checks-did-not-see-is-not-one-task`. Items 1.1, 1.2 and 1.4
      take the replacement probe as a fourth. A fixture gives every test an environment without repository
      variables.
2. New `components/workflow/test/ai/miniforge/workflow/dag_one_task_config_test.clj`: the shipped value is the one
   loaded; 1 and `Integer/MAX_VALUE` are taken; no key, 0, -1, 1.5, a string, nil or `Integer/MAX_VALUE` + 1 is
   refused.
3. The DAG suites, with real git in `projects/miniforge/test`: `dag-combined-output-integration-test` (its
   one-task cases run the bounded probes, and its failing-git case stubs `run-bounded`) and the other `dag-*` and
   `runner-completed-with-warnings` tests. A mutant that puts the probes back on `dag-merge-git/run-git` fails the
   failing-git case. After Copilot's review of 728fbb6534, two real-git cases there:
   `a-replaced-task-commit-is-not-marked-test` (a `git replace` of the task's commit by another commit of
   implement's work: the replacement's file lands, unmarked) and
   `a-repository-variable-in-the-environment-is-not-marked-test` (GIT_NO_REPLACE_OBJECTS in `process-env`: the
   work lands, unmarked). The failing-git case adds `for-each-ref`.
4. Mutants, each to fail the new tests: the deadline dropped, the interrupt flag not checked, the calling
   environment inherited, optional locks on, hooks on, a non-zero exit read, a fatal cause swallowed, and a 0 ms
   deadline accepted. After Copilot's review: the catch rethrows only an InterruptedException, and it rethrows
   only a direct Error or InterruptedException, not a wrapped one. Then the deadline's upper bound dropped. After
   the review of 728fbb6534: the environment check dropped, and the replacement probe dropped.
5. `poly check`.

### Results

On main f1b015294e with this change:

1. The two new namespaces: 6 tests, 58 assertions, 0 failures.
2. The 26 DAG namespaces, the new ones included: 240 tests, 836 assertions, 0 failures. Before the integration
   test's stub moved to `run-bounded`, its three failing-git cases failed, as Changes item 4 says.
3. Each test's fastest of three runs in one JVM: the new component tests take 0.2–1.4 ms. The integration test's
   cases, which run real git, take 187–1649 ms and are in `projects/miniforge/test` already.
4. Mutants: all 9 failed tests, and with the source restored, 0 failures. Failing assertions per mutant: deadline
   dropped 3, interrupt flag not checked 2, calling environment inherited 3, optional locks on 3, hooks on 1,
   non-zero exit read 4, fatal cause swallowed 4, 0 ms deadline accepted 1, and the probes back on
   `dag-merge-git/run-git` 3 (the integration test's failing-git cases).
5. `poly check`: exit 0, with workflow requiring `release-executor.interface` and release-executor's deps.edn
   without workflow. Its one warning, 207 for `model-gateway` in the miniforge project, is on main too.
6. release-executor's 19 test namespaces on its own classpath (`clojure -M:test` in
   `components/release-executor`), after the deps.edn change: 334 tests, 1096 assertions, 0 failures.
7. stratum-lint: no finding, and its autofix changed nothing. clj-kondo: no error or warning.
8. After Copilot's review of e7132d62c8, on e7132d62c8 with the new test: the two new namespaces, 7 tests, 64
   assertions, 0 failures; the new test is under 3 ms. The code already rethrew a wrapped cause
   (`resource-cleanup/fatal-cause` walks the cause chain), so only the test is new. The interrupt-only mutant
   fails 4 assertions and the direct-only mutant 3, all in the new test; with the source restored, 0 failures.
9. With the deadline's upper bound: the two new namespaces, 7 tests, 66 assertions, 0 failures; the config tests
   take under 3 ms. The mutant that drops the bound fails 1 assertion in `test-a-missing-or-bad-deadline-is-refused`;
   with the source restored, 0 failures. stratum-lint and clj-kondo: no finding.
10. After Copilot's review of 728fbb6534, on 728fbb6534 with the environment and replacement checks, merged with
    main ddba4adb29:
    1. The 26 DAG namespaces: 244 tests, 868 assertions, 0 failures. The two new namespaces: 8 tests, 85
       assertions.
    2. The fastest of three runs: the new component test takes 0.1 ms. The two new integration tests take 379 ms
       and 576 ms; they run real git and are in `projects/miniforge/test`.
    3. Mutants: with the environment check dropped, 7 assertions fail; with the replacement probe dropped, 8. With
       the source restored, 0 failures.
    4. `poly check`: exit 0; warning 207 is main's. stratum-lint: no finding, and its autofix changed nothing.
       clj-kondo: no error or warning.

## Deployment Plan

A new config file ships the 60 s deadline; nothing needs setting. Each probe takes milliseconds, so a working git
sees no change. A probe that runs past the deadline is stopped and the run verifies the work again.

A run whose process environment holds a repository variable, or whose checkout lists a ref under `refs/replace/`,
no longer counts as one task's verified tree, and its work lands unmarked.

## Related Issues/PRs

1. PR #3400 added the one-task check that these probes serve.
2. PR #3365 bounds implement's checkout probes the same way, and its `workflow.interface.checkout` re-exports
   `status-args`, `index-args` and `hides-file?` from this namespace; this PR does not change them.

## Checklist

- [x] Each one-task git probe runs within a configured deadline, hooks off, without the calling repository's git
  variables
- [x] A probe that cannot answer in time counts as no, and an interrupt propagates
- [x] The deadline is EDN config with a schema
- [ ] Every Copilot finding fixed or answered
