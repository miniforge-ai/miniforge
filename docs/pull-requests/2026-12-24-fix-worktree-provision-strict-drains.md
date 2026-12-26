<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(dag-executor): strict calls poll their output, and provisioning gits start no background work

## Overview

This PR is stacked on #3407 and answers its Copilot threads 5058402244
and 5058402258. It changes only strict calls: `run-runtime-timed` with
`{:strict? true}`, which only worktree provisioning's gits use under a
governed run's deadline (`deadline/git-options`).

1. A strict call reads stdout and stderr with
   `subprocess/drain-until-exit` drains. They never wait inside a read.
   They end once the git has exited and its pipes hold nothing more, and
   `cancel-poll!` stops them without closing a stream. Before, a strict
   call stopped its drains with `cancel-drain!`, which closes the
   stream. At a process's exit the JDK holds each stream while it reads
   what is left in the pipe, and a close waits for that hold to end.
2. A strict call has one stop, a delay shared by the timeout path, the
   interrupt path and an overflowing drain. A stream past the capture
   limit now forces that stop, `destroy-process-tree-by!`, with the
   call's deadline and SIGTERM floor. Before, the overflow callback ran
   `destroy-process-tree!` with its own 1 s waits. The stop covers the
   call's process tree as it stands when the stop runs.
3. Provisioning's strict gits run with `-c gc.auto=0 -c
   maintenance.auto=false -c core.fsmonitor=false`, so git starts no
   automatic gc, no automatic maintenance and no fsmonitor. The
   settings are `:strict-git-config` in `worktree.edn`, which the config
   schema checks. `run-git` puts them before `-C` and the subcommand.
   git passes `-c` settings to the gits it starts through
   `GIT_CONFIG_PARAMETERS`, so submodule gits get them too. They are on
   the command line only. The user's git config is unchanged, and a
   repository's own fsmonitor program does not run.

Calls that are not strict are unchanged.

Behaviour change: a strict call whose git exits while a process it
started still holds stdout returns git's exit at once. Before, its
reads waited until the deadline, and the call returned 124.

## Motivation

Copilot's review of #3407 at 59d40ee37b:

1. Thread 5058402244: the strict path stopped its drains with a stream
   close, which can block while the JDK's process reaper holds the
   stream, so the call could overrun its deadline. It asks for the
   polling drains and the non-blocking cancel that
   `subprocess/run-bounded` uses, with a regression test in which the
   close stays blocked.
2. Thread 5058402258: `stopping-drains`' overflow callback called the
   untimed `destroy-process-tree!`, not the strict stop. It asks for the
   chosen stop in both drain callbacks, with strict overflow covered.

The git settings keep provisioning's strict gits from starting git's
background work: automatic gc, automatic maintenance and fsmonitor.

## Changes in Detail

| File | Change |
|------|--------|
| `subprocess/interface.clj` | Exposes `drain-until-exit` and `cancel-poll!`. |
| `runtime/process.clj` | Aliases for both. `settle-drains!` takes the cancel fn as a fourth argument; the 2-arity passes `cancel-drain!`. |
| `oci_cli/process.clj` | `polling-drains`: drains that force the call's stop on overflow. `run-runtime-timed`: for a strict call, `polling-drains`, `cancel-poll!` and one shared stop. `await-output!` takes the cancel fn in place of `strict?`. |
| `worktree.clj` | `run-git` puts each `:git-config` entry before the args as a `-c` option. |
| `worktree/deadline.clj` | `git-options` adds `:git-config` to a strict bound. |
| `worktree/config.clj`, `worktree.edn` | `:strict-git-config`, a non-empty vector of `<key>=<value>` strings. |
| `worktree_test.clj` | `test-a-strict-provisioning-git-runs-with-gc-maintenance-and-fsmonitor-off` (new). `test-a-provisioning-bound-is-the-time-left-and-strict` expects the `:git-config` key too. |
| `oci_output_fixtures.clj` | `stalled-call!` stalls polling drains as well as blocking ones. |
| `strict_deadline_integration_test.clj` | Two new tests. The descendant test asserts exit 0. |

## Testing Plan

Run with a temporary `MINIFORGE_HOME`, with git configured as CI's is,
and with the JVM shown every CPU (`MINIFORGE_JVM_FOCUSED_CPUS=0`),
because the project tests measure time.

1. `test-a-strict-call-whose-streams-the-jdk-holds-ends-by-its-deadline`
   (new, project): both streams wrap a stand-in for the JDK's reaper.
   Every read, `available` and close waits until the test releases it.
   The strict call must time out with 124 before the bound plus the
   scheduling margin.
2. `test-a-strict-call-past-the-capture-limit-gets-the-strict-stop`
   (new, project): with a 16-byte capture limit, a call writing 17 bytes
   ends with the output-limit exit after one stop, the strict one.
3. `test-a-strict-provisioning-git-runs-with-gc-maintenance-and-fsmonitor-off`
   (new, component): a provisioning git under a deadline carries the
   three settings, named in the test, as `-c` options before `-C` and
   the subcommand. With no deadline it carries none.
4. `test-a-strict-call-with-a-descendant-holding-stdout-ends-by-its-deadline`
   keeps its name and now asserts exit 0. The reads end with the shell's
   exit, so the result no longer depends on whether the JVM closed the
   inherited pipe first.
5. `test-a-strict-call-stops-a-stalled-read-at-its-deadline` and
   `test-a-provisioning-bound-is-the-time-left-and-strict` keep their
   names. Only their fixture and expected map changed.
6. Mutants, each must be caught: blocking drains on the strict path; a
   stream close as the strict cancel; the untimed stop on overflow; each
   of the three settings dropped from `worktree.edn`.

### Results

1. The six namespaces (`strict-deadline-integration-test`,
   `oci-output-integration-test`, `worktree-test`,
   `process-strict-stop-test`, `oci-cli-test`,
   `oci-cli-fake-runtime-test`): 150 tests, 514 assertions, 0 failures,
   0 errors, run with `MINIFORGE_JVM_FOCUSED_CPUS=0`.
2. The new project tests take 308 ms (held streams) and 30 ms
   (capture limit); the new component test takes 2 ms.
3. Mutants, each caught:
   1. blocking drains on the strict path: 2 failures, in the
      capture-limit test and the descendant test;
   2. a stream close as the strict cancel: 1 failure, in the
      held-streams test;
   3. the untimed stop on overflow: 1 failure, in the capture-limit test;
   4. `gc.auto=0` dropped: 1 failure, in the settings test;
   5. `maintenance.auto=false` dropped: 1 failure, in the settings test;
   6. `core.fsmonitor=false` dropped: 1 failure, in the settings test.

## Deployment Plan

`worktree.edn` gains `:strict-git-config`, and the schema requires it.
A deployment that replaces `worktree.edn` must add the key. Nothing else
changes.

## Related Issues/PRs

1. PR #3407 (base): provisioning's git calls end at the deadline. This
   PR answers its threads 5058402244 and 5058402258.
2. PR #3352: bounds provisioning by the run's deadline.
3. N11 §2.2: the governed run's deadline.

## Checklist

- [x] Strict calls only; other callers unchanged
- [x] Component and project tests, with mutants
- [x] Tests of 100 ms or more under `projects/miniforge/test`
- [x] No new user-facing text
- [x] The git settings are config data (`worktree.edn`), schema-checked
