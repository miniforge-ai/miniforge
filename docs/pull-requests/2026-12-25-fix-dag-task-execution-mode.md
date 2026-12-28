<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): DAG task sub-workflows inherit the run's execution mode and runtime config

## Overview

A DAG task's sub-workflow now takes the run's `:execution-mode`, `:executor-config`, `:runtime-config` and
`:repo-url` from `task-sub-opts`. Each task still acquires its own environment, as `task-sub-opts`'s docstring and
`refuse-local-when-governed-required!` describe. That environment is now of the run's execution mode, built from
the run's executor and runtime config, and in a governed run its capsule's workspace is cloned from the run's
repository.

## Motivation

`task-sub-opts` builds a task's sub-workflow opts from a fixed list of the run's values. The list left out the
execution mode and the executor and runtime config. A task's sub-workflow then took the default mode,
`(get opts :execution-mode :local)` in `runner-preparation` and `acquire-execution-environment!`, and the default
executor and runtime config, rather than the run's. With a config that requires governed execution
(`[:execution :require-governed?]`), each task of a governed run was refused.

## Changes in Detail

1. `dag_sub_workflow.clj`:
   1. `run-environment-option-keys` (layer 0): `[:execution-mode :executor-config :runtime-config :repo-url]`, the
      run's options a task's sub-workflow takes as its own.
   2. `task-sub-opts` starts from those keys of the run's `:execution/opts`, then adds its own as before. The
      docstring says so.
   3. A run whose opts have no `:repo-url` key cloned from its input's `:repo-url`
      (`runner-preparation/acquire-environment` reads `(get opts :repo-url (get input :repo-url))`). Its task's opts
      take the input's URL, so its capsule clones the same repository. A key present in the run's opts wins, as it
      does for the run.
2. `runner_environment_governed_required_test.clj`: the namespace docstring's example of a run that would execute
   locally is now "a DAG task of a run that is not governed".
3. Every key that a task's `acquire-environment` and `acquire-execution-environment!` read, and where it comes
   from:
   1. `:execution-mode`, `:executor-config`, `:runtime-config`, `:repo-url`: the run's, from this change. The CLI
      sets `:repo-url` on the run's opts. `acquire-execution-environment!` puts it in a governed capsule's
      env-config, and `bootstrap-workspace!` clones the capsule's workspace from it; with none it clones nothing.
      The host worktree executor does not read it, so a local run's task acquires as before.
   2. `:repo-path`, `:branch`, `:llm-backend`, `:event-stream`: already passed by `task-sub-opts`.
   3. `:executor`, `:environment-id`, `:worktree-path`, `:capsule-workdir`: the run's own environment. Not passed,
      as before, so each task acquires its own.
   4. `:resume-workspace`, `:expected-start-commit`, `:skip-environment?`: a resumed run's and a data-only
      workflow's. A task's sub-workflow is a fresh run of a workflow that needs an environment.
4. The deadline. Since #3328, a governed run's registry slot carries `:deadline-ms`, the run's deadline
   (`runner-environment/with-probe-deadline`), and its capsule stops by then. A governed task's sub-workflow is a
   governed run, so it computes its own deadline when it acquires: the workflow's `:max-total-time-seconds`, else
   the runner default, `governed-time-limit-seconds`, 21600 s on main. `task-sub-opts` passes the run's
   `:execution/time-limit` as `:run-time-limit` (#3338), and `with-run-time-limit` keeps the earlier of the two, so
   a governed task's capsule stops by the parent run's deadline when that comes first.

## Testing Plan

1. JVM, `components/workflow`, new `dag_task_environment_test`. The executor registry is faked: it records the
   config it is built from and stops the acquisition there. No container runtime runs.
   1. A governed run's task builds a governed registry from the run's executor and runtime config, its
      acquisition is given the run's `:repo-url`, and its opts carry none of the run's own environment keys. With
      the clock fixed, the registry is exactly
      `{:docker {:image … :runtime-kind :podman :deadline-ms <now + governed-time-limit-seconds × 1000>}}`: the
      run's image and runtime kind, the task's own deadline, read from the default rather than a literal, and no
      `:worktree` slot. A run given its URL only in its input: its task's acquisition
      is given that URL. A run with a URL in both: the opts' URL.
   2. A run with no mode or `:local`: its task builds the host worktree registry, `{:worktree {}}`, as before.
   3. With governed execution required, a governed run's task is not refused and goes on to build its registry.
      A local run's task is refused, `:anomalies/forbidden`, before any registry is built, as before.
   4. After Copilot's review of 6195fa713a, the test reads a refusal with `try+` and a `map?` selector, not
      `ex-data` on the exception that wraps it: the governed-required check throws it with `throw-anomaly!`.
      Rule 211's globs cover source files only, so it does not require this in a test; the change follows its
      intent. The test's assertions are unchanged.
2. Mutants, each key dropped from `run-environment-option-keys` in turn:
   1. `:execution-mode`: 3 assertions fail. The task builds the worktree registry, and with governed execution
      required it is refused.
   2. `:executor-config`: 1 fails, the registry's image.
   3. `:runtime-config`: 1 fails, the registry's runtime kind.
   4. `:repo-url`: 1 fails, the repository URL the acquisition is given.
   5. The input's URL not passed: 1 fails, the input-only case.
3. On the tree merged with main a142616130, the workflow component's 200 test namespaces and the 4 DAG namespaces
   in `projects/miniforge`: 1345 tests, 5553 assertions, one failure and one error, both in
   `runner_checkpoint_test`'s `the-announced-path-is-absolute-for-a-relative-root`. That test announces a
   checkpoint path from a relative root and depends on the host's volumes; this PR does not touch it or what it
   calls. `dag_task_environment_test` alone: 3 tests, 15 assertions, no failure. `poly check` on that tree: no
   error; warning 207, model-gateway unused in the miniforge project, is main's.
4. stratum-lint (`bb lint:stratum-files`, whose autofix runs in place): no finding. With the fixed clock, the
   autofix moved `dag_task_environment_test`'s two helpers to layer 1 and its tests to layer 2, since both helpers
   now use `now`. clj-kondo: no error or warning.
5. After Copilot's review of 6195fa713a, with the `try+` change, on the tree merged with main ddba4adb29:
   `dag_task_environment_test`, `runner_environment_governed_required_test`, `runner_environment_codex_network_test`
   and the 23 DAG namespaces in `components/workflow` and `projects/miniforge`: 238 tests, 803 assertions, 0
   failures. `poly check`: no error; warning 207 is main's. stratum-lint and clj-kondo: no finding.
6. After Copilot's review of e4c7d62415, on the tree merged with main e8e47e4695:
   `test-a-governed-task-keeps-the-parents-earlier-deadline` gives a governed run a deadline 60 s away and checks
   that its task's registry gets that deadline, not the later one of its own. The mutant that drops the
   `:run-time-limit` forwarding from `task-sub-opts` fails it, 1 failure. Warm, best of three, the test takes
   0.1 ms, so it stays in the component. `dag_task_environment_test`'s 4 tests pass over three runs.

## Deployment Plan

No configuration change. A DAG task of a governed run now acquires a governed environment of its own, with the
run's executor and runtime config, so a governed DAG run holds one capsule for each running task as well as its
own, and needs the container runtime for each. Each task's capsule stops at the earlier of its own deadline,
21600 s after the task acquires it by default, and the parent run's deadline. A task of a
local run is unchanged. With `[:execution :require-governed?]`
set, the tasks of a governed run now run instead of being refused.

On main, a governed task still stops at implement. No workflow sets `:execution/write-session-files-fn`, so a
governed agent session is refused before its CLI starts (`session-files-refused`, #3211). The governed client wiring
(#3265) sets it. Until #3438 merges, a governed review and release would read implement's recorded files from the
host worktree, which holds the base; #3438 merges before #3265 does.

Known limit: a task with more than one parent in a governed run stops with `branch-unresolvable`. Its parents'
branches are merged on the host (`dag-merge/merge-parent-branches!`), and a governed task's branch is pushed from
its capsule, so the host does not have it. The task fails with that anomaly before its sub-workflow starts.
Merging parents for a governed task comes in a follow-up. A task with one parent clones its parent's pushed
branch into its capsule.

## Related Issues/PRs

1. #3338 (merged) passes the run's time limit in `task-sub-opts`, so a governed task's capsule stops by the parent
   run's deadline. `test-a-governed-task-keeps-the-parents-earlier-deadline` checks that for a governed task's
   registry.
2. #3340 (merged) warns about a governed capsule's open egress in `acquire-execution-environment!`, which each task
   of a governed run now goes through. A test that each task's environment warns follows this PR.
3. #3365 builds a governed implement's context pack only from a host worktree at the capsule's commit, a mismatch
   this PR makes reachable in a governed DAG chain. It merges before this PR.
4. #3438: a governed review and release read implement's files from the capsule's checkout. It merges before
   #3265.
5. #3265: the governed client wiring that lets a governed task's agent sessions run.

## Checklist

- [x] A governed run's DAG task acquires a governed environment from the run's executor and runtime config
- [x] A local run's DAG task is unchanged
- [x] With governed execution required, a governed run's DAG tasks are not refused
- [x] Each of the four keys has a mutant that the tests catch
- [x] A governed run's DAG task keeps the parent run's earlier deadline
- [ ] A test that each task's environment warns about open egress, after this PR merges
- [ ] Every Copilot finding fixed or answered
