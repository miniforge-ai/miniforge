<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): the model gateway's sidecar ends itself after the launch's time limit

## Overview

The model gateway's sidecar now has a lifetime: the capsule's time limit, plus the declaration's `:drain-ms`,
plus 120 s, the bound release puts on each stop and removal. The executor computes it when it prepares the
gateway and writes it into the gateway's config as `:lifetime-ms`. The gateway program counts it from its ready
line. Once it has passed, the gateway prints `{:model-gateway/lifetime-ended true}`, stops accepting, drains as
on the runtime's stop signal, prints its drained line and exits with status 0. A gateway launch with no time
limit is refused with `:egress/gateway-unbounded` before anything is created. Stacked on #3605.

## Motivation

N11 §2.2 has a capsule stop itself when its time limit passes, and the capsule's keep-alive does that. The
gateway's sidecar now stops itself too, with a bound taken from the same limit, so both containers of a gateway
acquisition end by themselves. The bound adds the drain time and the release's own 120 s to the capsule's limit,
so the sidecar outlives the capsule (§5.8.9 gives by how much).

## Changes in Detail

1. `model-gateway/main`:
   1. `config-problem` returns `:lifetime-ms-invalid` for a config without a positive whole `:lifetime-ms`, after
      the `:drain-ms` check. The gateway has no lifetime of its own. `system.edn` has the operator message.
   2. `end-lifetime!` marks the gateway stopping, prints the lifetime line and calls its `exit!` with 0. It does
      nothing once the gateway is stopping. It prints while it holds the `stopping` atom's lock.
   3. `-main` starts a daemon thread after the ready line. The thread waits `:lifetime-ms`, then calls
      `end-lifetime!` with `System/exit`. The exit runs the existing shutdown hook, which now sets `stopping`
      under the same lock before it stops the server and drains. So a stop signal that comes first leaves no
      lifetime line, and the drained line stays last either way.
2. `oci-cli/gateway`:
   1. `lifetime-ms` gives the sidecar's lifetime for a capsule time limit: the limit, plus `drain-ms`, plus
      `default-release-timeout-ms`, summed with `+'`. A sum that would pass Long/MAX_VALUE, from any of the
      three, is Long/MAX_VALUE, never a throw. A limit that is not an integer gives nil.
   2. `gateway-config` takes the lifetime and puts it in the config as `:lifetime-ms`.
3. `oci-cli/gateway-acquire`: `prepare` takes `now-ms`, the acquire's clock. After `resolve-gateway`'s checks it
   reads the capsule's time limit as the capsule does (`launch/with-launch-time-limit`): the soonest of the time
   left before `:deadline-ms`, `:time-limit-ms` and the task's timeout. It refuses with `:egress/gateway-unbounded`
   when there is none (`:gateway/unbounded`), or when `lifetime-ms` gives no positive whole number
   (`:gateway/lifetime-invalid`, naming the limit). Otherwise the launch holds the lifetime under `:lifetime-ms`.
4. `oci-cli/gateway-sidecar`: `start!` passes the launch's `:lifetime-ms` to `gateway-config`.
5. `oci-cli`: `acquire-environment!` passes the clock to `prepare`.
6. N11-delta-2:
   1. §5.8.4 item 4 adds `:lifetime-ms` to the gateway's config, taken from the launch's time limit.
   2. §5.8.9 step 1 takes the sidecar's lifetime. A new paragraph gives the lifetime and its refusal. It also
      says what a release after the gateway has exited does, and how long the sidecar outlives the capsule: at
      least the drain time plus 120 s, less the time from the sidecar's ready line to the capsule's start and the
      keep-alive's rounding up to a whole second.
   3. §5.8.10 says the end of the lifetime stops the gateway as the stop signal does. The lifetime line, like the
      ready line, is not a request line.
   4. New conformance row N11D2.EG.52 and Test Obligation 54.
   5. Annex A names `lifetime-ms`, `prepare`'s refusal and `end-lifetime!`.
7. Tests:
   1. The gateway fixture's launch has a 10-minute `:time-limit-ms`, so its gateway has a lifetime.
   2. `gateway-test`:
      1. `lifetime-ms` adds 5000 and 120000, or a declared `:drain-ms`.
      2. The longest task timeout gives Long/MAX_VALUE, sums that reach Long/MAX_VALUE or one below it are
         exact, and sums that would pass it give Long/MAX_VALUE. A declared `:drain-ms` of Long/MAX_VALUE,
         which the backend schema accepts, gives Long/MAX_VALUE.
      3. A non-integer limit gives nil.
      4. The config holds the lifetime.
      5. A lifetime line before the drained line, both in the form the gateway prints them, gives whole evidence.
   3. `gateway-acquire-test`:
      1. The launch's lifetime comes from `:time-limit-ms`, from the deadline alone, from the task timeout
         alone, and from the soonest of the three.
      2. A launch with no limit or a nil one is refused naming the backend.
      3. A limit of 1.5, `"600000"` or -10000000 is refused naming it.
   4. `oci-cli-gateway-test`: an acquire with no time limit is refused before any runtime call.
   5. `gateway-sidecar-test`: the staged config holds the launch's lifetime.
   6. `main-test`:
      1. A config without a positive whole `:lifetime-ms` does not start.
      2. `end-lifetime!` prints its line under the lock and then exits with 0, once only, and does nothing once
         stopping.
   7. Project tests:
      1. `main_process_integration_test` runs the program under bb with a 300 ms lifetime. The program exits 0 by
         itself, and its lines are the ready line, the lifetime line and the drained line with 0 requests, in
         that order.
      2. `gateway_config_integration_test`: the executor's config, lifetime included, passes the gateway's
         startup check, for the longest task timeout too.

## Testing Plan

1. Component tests, run through the JVM scheduler, with every `ps` listing by name caught before the runtime:
   1. 36 namespaces: the 29 dag-executor namespaces the gateway PRs run, and the 7 model-gateway ones.
   2. They ran 495 tests and 3811 assertions, with 0 failures and 0 errors.
   3. No listing reached the runtime.
2. Each mutant below, loaded in memory and then restored, fails the rows named:
   1. No lifetime check in `config-problem`: 6 failures in `main-test`.
   2. `end-lifetime!` prints and exits while stopping: 2 failures.
   3. `end-lifetime!` prints without the lock: 1 failure.
   4. A wrapping sum in `lifetime-ms` (`unchecked-add`): 4 failures in `gateway-test`.
   5. No release bound in `lifetime-ms`: 9 failures.
   6. The sum before Copilot's review, which added the drain time and the release bound with `+`: 1 error, the
      declared Long/MAX_VALUE row.
   7. `prepare` without the lifetime refusal: 15 failures and 2 errors.
   8. `start!` stages no lifetime: 1 failure in `gateway-sidecar-test`.
   9. After restoring: 92 tests, 0 failures.
3. Project tests: `main_process_integration_test` and `gateway_config_integration_test`, 3 tests and 18
   assertions, 0 failures.
4. Timing, six passes each:
   1. The new and changed component rows take at most 13.7 ms after their first pass. The sidecar start row is
      the slowest, at 11.8 to 13.7 ms. No first pass takes 50 ms.
   2. The process tests take 67 to 198 ms (SIGTERM) and 353 to 362 ms (lifetime) over three passes each, so they
      stay in the project's tests.
5. A Podman probe, client 5.8.2 and machine 5.8.3, with a fake credential and no network:
   1. It ran the program from this branch in the local gateway image, hardened as `sidecar-run-args` runs it,
      with a 1500 ms lifetime.
   2. The secret tmpfs was in the sidecar's mount namespace while it ran. The sidecar exited with code 0 by
      itself, and the process that held that namespace was gone.
   3. `logs` gave the ready, lifetime and drained lines. `exec` into the exited sidecar failed.
   4. `stop` of the exited sidecar returned 0, and `logs` after it still gave the three lines. `rm` removed it.
6. Lint on every changed file: cljfmt, clj-kondo with 0 errors and 0 warnings, stratum lint with no rewrite, and
   markdownlint.

## Deployment Plan

No caller sets `:model-gateway/backend` yet (Annex A), so no production launch changes. `runner_preparation`
passes a run limit's deadline to the acquire as `:deadline-ms` (`capsule-deadline-ms`), and `runner_environment`
puts it in the env-config, so a run with a limit gives its gateway launch one. Merge after #3605.

## Related Issues/PRs

1. Stacked on #3605, which is stacked on #3582, #3575 and #3376.
2. #3265: sets `:model-gateway/backend`.
3. N11 §2.2: a capsule stops itself when its time limit passes.

## Checklist

1. [x] Each commit is under 200 reportable lines and the PR under 600.
2. [x] The spec, its conformance row, its test obligation and Annex A change in this PR.
3. [x] New tests are named for their behavior. Process tests are in `projects/miniforge/test`.
4. [x] Messages go through the catalogs.
5. [x] No test sleeps, and every credential in the tests and the probe is fake.
