<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): an OCI capsule stops itself by its deadline

## Overview

N11 §2.2 (Capsule Boundaries, **Time**) says a capsule MUST enforce the
task timeout and MUST stop itself when it expires. An OCI capsule
(Podman, Docker or nerdctl) ran `sleep infinity` as its main process, so
it lived until the run released it. This PR makes the capsule honour a
time limit or a deadline when it is given one:

1. `launch/build-launch-plan` makes the keep-alive `/bin/sleep <seconds>`
   when env-config carries `:time-limit-ms`, rounded up to whole seconds,
   so the capsule never stops before the limit. When `sleep` exits, the
   container stops and every command in it ends. Without a limit the
   keep-alive is `sleep infinity`, as before.
2. env-config may carry `:deadline-ms` instead, the epoch millisecond
   the capsule's run must end by. `acquire-environment!` turns it into
   the `:time-limit-ms` left at launch: after any task-image build and
   after the image's digest resolves, which can pull a digest-pinned
   image that is not a task image, and after the image's ENV is read,
   just before the security gate builds the plan
   (`launch/gate-before-deadline`, `launch/with-launch-time-limit`).
   Time spent acquiring is not added to the capsule's life. With no
   time left then, or once the gate has run, it launches nothing and
   returns the standard `:timeout` error, with the catalog text
   `:oci/deadline-passed`.
3. `container/create-container` no longer derives `--stop-timeout` from
   the plan's `:time-limit-ms`.
4. With `:deadline-ms`, acquisition itself ends by the deadline. Its
   timeout, 120 s or env-config's `:acquisition-timeout-ms`, becomes the
   time left before the deadline when that is less
   (`launch/acquisition-timeout-ms`, `launch/acquire-by-deadline`). At
   the deadline the acquire is cancelled: the step running then (an
   image build or pull, the gate, the container create, the bootstrap)
   is interrupted, and the process runners destroy that step's runtime
   process. Cleanup runs out of reach of the interrupt, as it does for
   the acquisition timeout, and an acquire that still finishes is
   released. With the deadline already passed no step runs.
5. A task's own `:resources/timeout-seconds`, under env-config's
   `:resources` (N11 §5.1), bounds the capsule too. Its limit is the
   soonest of the time left before `:deadline-ms`, a given
   `:time-limit-ms` and that timeout, so a task without a timeout of its
   own lives as long as its run. On main the OCI executor never read
   the value. One that is not a positive whole number of seconds refuses
   the acquire with `:invalid-capsule-deadline` and the catalog text
   `:oci/invalid-timeout`; nothing is built or launched.

No caller on main passes `:time-limit-ms`, `:deadline-ms` or a
`:resources/timeout-seconds` to an OCI capsule yet, so this PR changes
nothing for any current run. #3328,
stacked on this PR, gives a governed run's capsule its deadline.

## Motivation

This is the executor half of N11 §2.2 for the default governed runtime.
It was the first commit of #3328. That PR grew past the 600-line PR
budget once its review fixes landed, so it is split by component: this
PR is the dag-executor part, and it holds on its own.

The deadline form answers a Copilot finding on #3328: a capsule given
the run's whole limit at acquisition outlives the run by however long
the run took to get there. Reading the clock at launch bounds the
capsule by the run's deadline.

Why remove the derived `--stop-timeout`: that flag is the wait between
SIGTERM and SIGKILL when something stops the container, not a lifetime.
With a limit of an hour it would become `--stop-timeout 3600`, and a
plain `podman stop` of that capsule would wait an hour. `sleep` runs as
PID 1, and PID 1 ignores SIGTERM, so only the SIGKILL after that wait
would end it. The release already passes its own wait (`stop -t`).

### Review fixes

Copilot's review of this PR found two gaps, fixed here:

1. The clock was read before the gate resolved the image's digest, so
   a slow pull could launch a keep-alive that ran past the deadline.
2. An explicit nil `:time-limit-ms` next to a `:deadline-ms` made
   `with-launch-time-limit` throw.

Copilot's review of #3328 found a third (thread 5053763364): acquisition
kept its own 120 s timeout, so a run whose deadline fell inside
acquisition stayed in it, and held its owner lock, until acquisition
ended. Item 4 of the Overview bounds acquisition by the deadline.

Copilot's second review of this PR found two more (threads 5053709739
and 5053709768):

1. The gate read the image's ENV (`image-env`) after the clock was
   read, so a slow inspection made the keep-alive outlast the deadline
   by the time the inspection took. `acquire-environment!` now reads
   the ENV before the clock, with the digest, and hands both to the
   gate.
2. The clock-order test slept 30 ms twice to make its point. It now
   runs on an atom clock, which the stubbed pull and ENV read advance.

Copilot's third review of this PR found one more (thread 5054048844).
`test-an-acquire-ends-at-its-deadline` required the stubbed resolver to
be interrupted, but its 40 ms deadline starts before the worker reaches
the resolver. If setup takes that window, the acquire times out without
running the resolver, as it should, and the assertion failed. The test
now checks two things that do not depend on scheduling. First, with
`with-acquisition-timeout` stubbed, the acquire is given the time left,
not 120 s. Second, a 40 ms deadline returns `:timeout` in under a
second and launches nothing, and a step that had started is
interrupted. A step the worker never reached is not required to be.
The case with the deadline already passed, where no step runs, is
unchanged.

Its fourth review found two more:

1. `create-container` put the keep-alive after the image as its
   command, so an image whose ENTRYPOINT ignores its arguments, such as
   `["sh", "-c", "exec sleep infinity"]`, ran its own process instead,
   and the capsule did not stop at its limit (thread 5054353901). A
   time-limited launch now passes `--entrypoint sleep` and the seconds
   as the command, so the keep-alive runs whatever the image sets.
   Docker, Podman and nerdctl take the same flag. A launch whose plan
   has no limit keeps the image's entrypoint, whatever its command, as
   before.
2. `session-mount-test` stubbed the gate and `image-exists?`, but
   acquisition now resolves the digest and reads the ENV before the
   gate, so the test ran a real `podman image inspect` (thread
   5054454282). It now stubs `resolve-image-digest!` and `image-env`.

Its fifth review found two more, and CI found a third:

1. The keep-alive ran `sleep` by name, which the runtime looks up on the
   container's PATH, and an untrusted task keeps its PATH. A PATH that
   names the workspace first could run the task's own `sleep`, which
   need not end by the limit (thread 5058183492). The time-limited
   keep-alive is now `/bin/sleep`, which every bundled task image has.
   Without a limit it stays `sleep infinity`: nothing has to end by a
   time there.
2. Rounding the limit up to whole seconds added 999 ms first, which
   overflowed for the largest task timeout `invalid-timeout?` accepts,
   `(quot Long/MAX_VALUE 1000)` seconds, so that acquire failed
   (thread 5058183506). The keep-alive now divides, then adds one second
   when there is a remainder.
3. `test-a-task-image-is-healthy-while-its-keep-alive-is-pid-1` checked
   every image `task-runner-images` lists. On main that includes the
   model gateway sidecar (:gateway, #3318), whose Dockerfile has no
   HEALTHCHECK, so the test failed. images.edn has no field that marks a
   task image, so the test leaves the sidecar out by name
   (`sidecar-image-keys`), and checks that some image is left. PR #3342
   removes the gateway from `task-runner-images`. images.edn and
   `task-runner-images` do not change here.

## Changes in Detail

1. `dag-executor` `oci_cli/launch.clj`: new private `keep-alive-command`,
   `["/bin/sleep" "<seconds, rounded up>"]` for a limit and
   `["sleep" "infinity"]` without one. `build-launch-plan` uses it for
   `:command`.
2. `dag-executor` `oci_cli/container.clj`: `create-container` drops the
   derived `--stop-timeout`. Its docstrings say the plan's command
   carries the limit.
3. `dag-executor` `oci_cli/process.clj`: the `default-stop-timeout`
   docstring now says it is the release's `stop -t` wait, not a floor for
   a derived value.
4. `dag-executor` `oci_cli/launch.clj`: new `deadline-passed?` (true
   when `:deadline-ms` is at or before a given time),
   `with-launch-time-limit` (env-config with the `:time-limit-ms` left
   until `:deadline-ms`, or the given limit when that is earlier, a nil
   limit counting as none; unchanged without a deadline),
   `deadline-passed-result` (the `:timeout` result) and
   `gate-before-deadline`. That one reads the clock, refuses the launch
   when the deadline has passed, and otherwise runs the gate on
   `with-launch-time-limit` of env-config. It reads the clock again
   after a passing gate and refuses the launch if the deadline passed
   meanwhile.
5. `dag-executor` `oci_cli.clj`: `acquire-environment!` resolves the
   image's digest and reads its ENV first and hands both to the gate,
   then runs the gate through `gate-before-deadline`.
6. `config/dag-executor/runtime/messages/en-US.edn`: `:oci/deadline-passed`.
7. `dag-executor` `oci_cli/launch.clj`: new `acquisition-timeout-ms` (the
   acquisition timeout, or the time left before `:deadline-ms` when less;
   a nil or non-positive timeout leaves only the deadline) and
   `acquire-by-deadline` (`with-acquisition-timeout` with that timeout,
   or the `:timeout` result without running the acquire when the
   deadline has passed). `acquire-environment!` runs its body through
   `acquire-by-deadline`.
8. `dag-executor` `oci_cli/acquisition.clj`: the `with-acquisition-timeout`
   docstring said a cancel does not reach child processes. It does: the
   process runners destroy the process tree when interrupted, as
   `run-runtime-returns-interrupted-result-test` checks.
9. `dag-executor` `oci_cli/container.clj`: a time-limited plan's
   keep-alive is the container's entrypoint (`--entrypoint`), its
   arguments the command.
10. `dag-executor` `oci_cli/launch.clj`: `with-launch-time-limit` takes
    the soonest of the time left, the given `:time-limit-ms` and the
    task's `:resources/timeout-seconds`. New `invalid-timeout?` and
    `invalid-timeout-result`; `acquire-by-deadline` returns that result
    before the deadline check, without running the acquire.
    `config/dag-executor/runtime/messages/en-US.edn`:
    `:oci/invalid-timeout`.
11. `Dockerfile.task-runner` and `Dockerfile.task-runner-clojure`: the
    HEALTHCHECK checks that PID 1 is the keep-alive, by reading
    `/proc/1/comm`: `sleep` when miniforge starts the container, with or
    without a limit, or `sh` under the image's own CMD, whose `wait`
    exits when its sleep does. It was `pgrep -f "sleep infinity"`, which
    a time-limited keep-alive, `sleep <seconds>`, does not match, so this
    PR's capsules would have been reported unhealthy. `pgrep -x sleep`
    would match any sleep an agent runs in the capsule, and the clojure
    image's Ubuntu base may not have pgrep. Nothing in miniforge reads
    the health status; `podman ps` and `docker ps` show it.

### Existing task images

On main, `ensure-task-image!` (PR #3326) builds a task image only when
no image has its name. A host that already has
`docker.io/miniforge/task-runner:latest` or `task-runner-clojure:latest`
keeps the old HEALTHCHECK until that image is removed. With PR #3337,
each process builds the task image from its bundled context, keyed by
the context's sha256, so the change applies on the next run.

### Behaviour for callers that pass no limit

`keep-alive-command` returns `["sleep" "infinity"]` for a nil limit,
which is the command main uses. The removed `--stop-timeout` was added
only when the plan carried `:time-limit-ms`. `with-launch-time-limit`
returns env-config unchanged when it has no `:deadline-ms`,
`:time-limit-ms` or task timeout, so the gate sees the same config as
on main. A caller that passes neither key gets
the same `run` argv as on main. The `oci-cli-test` case "without a plan
the container keeps running until released" checks it. The digest is
resolved by the same function as on main, once, after the task-image
build and before the gate rather than inside it, and the gate gets it
unchanged. The ENV is read the same way, by `image-env`, once, when
there is a digest. A failed build ends the acquire before the digest is
resolved, as on main. Without `:deadline-ms`,
`acquisition-timeout-ms` returns the same timeout as main, 0 and nil
included, so `with-acquisition-timeout` runs as on main.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `oci-cli-security-gate-test`: the keep-alive carries the limit
   (`build-launch-plan-passes-optional-fields-through-test`), rounded up
   to whole seconds (`test-a-keep-alive-of-part-seconds-sleeps-the-next-whole-second`).
2. `oci-cli-test`: `test-a-plans-time-limit-reaches-the-container-as-its-entrypoint` replaces
   `create-container-stop-timeout-test`. A plan's limit reaches the
   container as its keep-alive, `--stop-timeout` is never passed, and a
   container without a plan runs `sleep infinity`.
3. `oci-cli-security-gate-test`:
   `test-a-capsule-gets-the-soonest-of-its-deadline-limit-and-task-timeout`,
   formerly `with-launch-time-limit-test` (time left, 6 h included; an
   earlier given limit kept; a task timeout sooner than the time left
   kept, a later one cut to the time left; without a deadline the task
   timeout or the given limit, else unchanged, nil included),
   `test-an-invalid-task-timeout-launches-nothing` (0, a negative, a
   fraction, a string, nil and a value past the 64-bit range each give
   `:invalid-capsule-deadline` with the catalog text, and the acquire
   does not run), `test-a-deadline-has-passed-once-no-time-is-left`, and
   `test-the-gate-gives-the-time-left-and-refuses-a-passed-deadline` (the gate sees the time left; a deadline
   passing while the gate runs, or before it, launches nothing), and
   `test-a-capsule-sleeps-no-longer-than-the-time-left-at-launch`, on an atom clock
   the stubbed pull and ENV read advance: a passed deadline returns
   `:timeout` and creates no container; a deadline ten minutes ahead
   launches `sleep 600` with the whole ten minutes; a pull that takes
   20 s, an ENV read that takes 15 s, or both, leave exactly that much
   less; a deadline 10 s ahead that passes during either launches
   nothing.
4. `oci-cli-security-gate-test`: `test-the-acquisition-timeout-is-its-setting-or-a-sooner-deadline` (the
   timeout unchanged without a deadline, 0 included; a sooner deadline
   bounds it, with or without a timeout; a sooner timeout is kept) and
   `test-an-acquire-ends-at-its-deadline` (the acquire is bounded by the
   time left, not 120 s; a step that would take 2 s, with the deadline
   40 ms away, ends with `:timeout` in under a second, launching
   nothing, and is interrupted if it had started; with the deadline
   passed, a step that throws is never reached).
5. `execution-plan-test`, `session-mount-test` and `executor-test` still
   pass. `session-mount-test`'s capsule test now stubs the digest and
   ENV reads, so it runs no container runtime.
6. `oci-cli-test`: `test-a-plans-time-limit-reaches-the-container-as-its-entrypoint` checks that a
   plan's limit puts `--entrypoint sleep` before the image and the
   seconds after it, and that a container without a plan gets neither
   `--entrypoint` nor `--stop-timeout`. A source mutant that passes the
   keep-alive as the command, after the image, as before, must fail it.
7. `task-image-healthcheck-integration-test` (new, under
   `projects/miniforge/test`, since it runs each command in a shell):
   each task Dockerfile's HEALTHCHECK command, run with a stand-in file
   for `/proc/1/comm`, passes for `sleep` and `sh` and fails for
   `bash`. A source mutant that restores the `pgrep -f "sleep
   infinity"` check must fail it. `dockerfile-pins-test` must still
   pass on both Dockerfiles: its piped-install rule reads `|sh` as a
   pipe into a shell, so the command names its two patterns with `-e`
   rather than as `sleep|sh`.
8. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.
9. Mutants: `deadline-passed?` always false (launch past the deadline),
   `with-launch-time-limit` returning env-config unchanged (ignore the
   deadline), `with-launch-time-limit` dropping a given earlier limit,
   `with-launch-time-limit` treating a nil limit as a number, and
   `gate-before-deadline` without the check after the gate. The gate
   tests catch each one, as they do `acquire-by-deadline` ignoring the
   deadline, `acquisition-timeout-ms` ignoring it, and
   `acquire-by-deadline` running the acquire after a passed deadline.
   Two source mutants restore the old order: one resolves the digest
   and reads the ENV inside the gate, after the clock is read; the
   other reads only the ENV there. Each must fail the clock-order test.
   A third source mutant removes the `future-cancel` from
   `with-acquisition-timeout`, so a step running at the deadline is
   not interrupted. `test-an-acquire-ends-at-its-deadline` must catch it.
   For the task timeout: the timeout ignored; `max` for `min`; the
   invalid-timeout refusal removed; and its range check removed.

Results on this branch: the five namespaces above and #3326's
`oci-cli-image-test`, 178 tests, 803 assertions, 0 failures, 0 errors.
`test-a-capsule-sleeps-no-longer-than-the-time-left-at-launch` takes 1 ms and
`test-an-acquire-ends-at-its-deadline` 55 ms, most of it the 40 ms to its
deadline; the other new tests take 1 ms or less. All eight mutants are
caught. The ENV-only source mutant fails 2 assertions (a limit of
600000 where 585000 was due, and 580000 where 565000 was).
The digest-and-ENV source mutant fails 3 assertions. The
no-interrupt source mutant fails 1 assertion in each of 3 runs.
`oci-cli-security-gate-test` passed 5 more runs in a row, 33 tests and
168 assertions each.

After the fourth review's fixes: `oci-cli-test`,
`oci-cli-security-gate-test`, `oci-cli-container-test`,
`oci-cli-image-test`, `oci-cli-fake-runtime-test`, `session-mount-test`,
`environment-deadline-integration-test` and `executor-test`, 196 tests,
894 assertions, 0 failures, 0 errors. `test-a-plans-time-limit-reaches-the-container-as-its-entrypoint`
takes 0 ms, and
`test-an-oci-capsule-that-does-not-start-leaves-no-session-directory`,
the session-mount test given the stubs, 13 ms. The entrypoint
source mutant fails 2 assertions in `test-a-plans-time-limit-reaches-the-container-as-its-entrypoint`.

After the HEALTHCHECK fix: `task-image-healthcheck-integration-test` and
`dockerfile-pins-test`, 5 tests, 158 assertions, 0 failures, 0 errors.
The HEALTHCHECK test takes 109 ms, so it is a project test. The source
mutant that restores the `pgrep -f "sleep infinity"` check fails 3
assertions.

After the task timeout: `oci-cli-security-gate-test`, `oci-cli-test`,
`oci-cli-container-test`, `oci-cli-image-test`,
`oci-cli-fake-runtime-test`, `session-mount-test` and
`environment-deadline-integration-test`, 171 tests, 825 assertions, 0
failures, 0 errors. The two new tests take 2 ms or less. Each of the
four mutants is caught: the timeout ignored, 2 failed assertions; `max`
for `min`, 3; the refusal removed, 18; the range check removed, 3.
After the test's numbers were named, `oci-cli-security-gate-test` ran 34
tests and 191 assertions, 0 failures, 0 errors, with the same four
mutants caught by the same counts. clj-kondo reports nothing, and `bb
lint:stratum-files` passes on the changed files.

A rename commit gives the eight tests this PR adds `test-<behavior>`
names and `given … → …` descriptions, names their numbers, and has the
stalled-step stub wait on a promise in place of `Thread/sleep`. No
assertion changes what it checks.
After it: `oci-cli-security-gate-test`, `oci-cli-test` and
`task-image-healthcheck-integration-test` ran 110 tests and 462
assertions, 0 failures, 0 errors. `bb lint:stratum-files` then moved
three gate tests, and the healthcheck's `healthy?` and test, up one
layer, because they now read the new named values. The test bodies did
not change. clj-kondo reports nothing, and `bb lint:stratum-files`
passes on the three files.

### Merge with #3326

PR #3326 builds a missing task image before the gate (`ensure-task-image!`)
and never pulls it. The merge keeps that order and this PR's: the task
image is built, then its digest is resolved (only when the build is
ok), then the clock is read and the gate runs (`gate-before-deadline`,
given the resolved digest). A failed build ends the acquire as on main.

### Fifth review

1. `oci-cli-security-gate-test`:
   `test-the-keep-alive-ignores-the-tasks-path` (new): a plan whose
   PATH puts `/workspace/bin` first keeps that PATH, and its keep-alive
   is `/bin/sleep`. `test-the-largest-accepted-task-timeout-gets-its-keep-alive`
   (new): the largest accepted timeout passes `invalid-timeout?` and
   gives a keep-alive of that many seconds. The three existing tests that
   check a time-limited keep-alive now expect `/bin/sleep`; that
   expected argv is their only change, so they keep their names.
2. `oci-cli-test`: the time-limited plan fixture and its `--entrypoint`
   expectation say `/bin/sleep`, the only change, so the test keeps its
   name.
3. `keep-alive-path-integration-test` (new, project test: it waits a
   second): the plan's keep-alive, run through `env` with a PATH whose
   first directory holds a `sleep` that runs 30 s whatever it is asked,
   ends within 5 s and exits 0.
4. `task-image-healthcheck-integration-test`: as item 3 of the fifth
   review above.
5. Mutants, each must be caught: the time-limited keep-alive by name;
   the rounding that adds 999 first; the sidecar checked.

Results: the eight namespaces the change touches, the two project
tests among them, ran 150 tests and 642 assertions, with 0 failures and
0 errors. The keep-alive test took 1017 ms, the healthcheck test 72 ms,
and the two new gate tests under 1 ms. Mutants, all caught: the
keep-alive by name, 7 failures and 1 error, in the shadowing test and
the three gate tests that expect `/bin/sleep`; the rounding that adds
999 first, 1 error, the overflow, in the largest-timeout test; the
sidecar checked, 1 failure and 3 errors, as in CI. clj-kondo: 0 errors,
0 warnings on the five files. `bb lint:stratum-files` passes and changes
no file.

The shadowing test's error under the first mutant came from reading the
exit value of a process still running. It now reads the exit value
only once the process has ended, and the run on the merge of main
below covers that change.

No test starts a real capsule.

### Main merges

1. f2657c76c3 merges main a8306f365c. Its one conflict is in
   `runtime/messages/en-US.edn`: the merge keeps this PR's
   `:oci/deadline-passed` and `:oci/invalid-timeout` and main's
   `:oci/git-token-invalid` (PR #3379).
2. 30ff56ba41 merges main 39416775af, with no conflict. It brings in
   PR #3388 (a run completed with warnings ends the pipeline loop) and
   PR #3370 (a Kubernetes capsule's deadline).

Results, the same on each merge: the eight namespaces of the fifth
review ran 154 tests and 656 assertions, 0 failures, 0 errors. On the
second merge the keep-alive test took 1027 ms and the healthcheck test
168 ms. The keep-alive-by-name mutant was caught with 2 failures and no
error, both in the shadowing test, which now reads the exit value only
once the process has ended. The commit hook's suites ran 415 tests with
1709 assertions and 36 tests with 1748 assertions, 0 failures.

## Deployment Plan

None. Nothing passes a limit or a deadline until #3328 merges.

## Related Issues/PRs

1. #3328, stacked on this PR: a governed run's deadline, given to its
   capsule.
2. PR #506, closed unmerged: the earlier attempt on
   `feat/n11-artifact-export-timeout`. Only its `--stop-timeout` part
   landed, which this PR removes.
3. #3337 changes the task-image build at the same acquire site. The
   build runs inside the acquire, so the deadline bounds it too.
4. N11 §2.2; N11 §12 N11.CP.2 (time bounds).

## Checklist

- [x] No change for callers that pass no limit or deadline
- [x] A refused launch is data: the `:timeout` result code and catalog
      text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] Component tests each take well under 100 ms; the 109 ms
      HEALTHCHECK test is under `projects/miniforge/test`
