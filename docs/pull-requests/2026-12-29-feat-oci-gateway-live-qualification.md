<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): a gateway launch checks the runtime's live facts before anything exists

## Overview

N11-delta-2 §8.1 and EG.45: a runtime gets `:network-modes/isolated` only when its live facts match its registry
qualification. A gateway launch whose profile needs an isolated network now checks this in `prepare`, after
`check-capabilities` and before anything exists. A runtime whose facts do not match is refused with
`:egress/runtime-unqualified`, naming the fact. The executor reads the facts once, with one `info` call, the first
time a gateway launch needs them. Live tests on Podman run a gateway launch end to end and check that a rollback
leaves nothing. Stacked on #3676.

## Motivation

Copilot's review of #3575 (thread 5068349673) found that `prepare` checked the runtime's declared capabilities
but not its live facts, though `check-isolated` existed. A descriptor declares what a runtime kind can do. It
cannot tell a qualified setup from a rootless one, another network backend or an older version. This PR must be on
main before the first PR that lets a production path set `:model-gateway/backend` (#3575's condition 3).

## Changes in Detail

1. `oci-cli/gateway-acquire`:
   1. `check-qualified`: ok unless the profile's capabilities (`topology/profile-capabilities`) include
      `:network-modes/isolated` and `network/check-isolated` refuses the runtime's facts. It reads the facts only for
      such a profile.
   2. `prepare` takes the executor's `runtime-facts` and runs `check-qualified` last, once every earlier check
      passes: the backend, the agent backend, the records, the capabilities, the topology (which still refuses
      `:none` and `:full`), `resolve-gateway` and the sidecar's lifetime (#3676). A refused launch never reads the
      facts.
2. `oci-cli`: the executor record gains `runtime-facts`. The factory sets it to `network/kept-once-read` of
   `network/runtime-facts`. That keeps the first read that succeeds, so one executor makes one good read. A read
   that fails (`info` fails, times out or does not parse) returns nil and is not kept: that launch is refused as
   `:info`, and the next gateway launch reads again. A deref that finds nothing kept reads under a lock, so
   concurrent gateway launches make one read and share it. A launch waiting on that lock waits as long as the read
   takes, up to the `info` call's 120 s bound. An interrupt ends its wait with `InterruptedException`. A record
   built without `runtime-facts`, as tests do, refuses a gateway launch whose profile needs an isolated network, as
   facts that could not be read (`:info`).
3. `oci-cli/network`: `kept-once-read`, the deref-able above, and the `runtime-facts` docstring says a caller keeps
   a successful read.
4. `gateway_rollback_integration_test` (new, in `projects/miniforge/test`): two live Podman tests and one stubbed
   test, described in Testing Plan 4.
5. N11-delta-2 Annex A: the gateway bullet and the registry bullet say that `prepare` calls `check-isolated`
   through `check-qualified`, with the facts the executor keeps once a read succeeds. They no longer say only tests
   call it.

### The rollback's name filter on each runtime

`remove-attempt-containers` and the sidecar's listing filter by `name=^<name>$`. Docker stores a container name
with a leading `/`. I checked the anchored filter against each runtime's source:

1. Docker (moby `daemon/list.go`): the name filter is tried on the name with its `/` and again without it, and
   `filters.Match` is a regular expression match, so `^<name>$` matches.
2. Podman (`pkg/domain/filters/containers.go`): it removes `/` from the filter value and matches the name as a
   regular expression.
3. nerdctl (`pkg/cmd/container/list_util.go`): it matches the regular expression against the name label, which has
   no `/`.

No runtime needs a different form, so `registry.edn` gains no override.

## Testing Plan

1. New unit tests:
   1. `gateway-acquire-test/test-an-isolated-profile-needs-the-runtimes-qualified-facts`: facts the registry
      accepts give a launch. A rootless runtime is refused naming `:rootless`. No facts, or facts that could not be
      read, are refused as `:info`. An agent backend mismatch, `:restricted` and `:none` never read the facts.
   2. `oci-cli-gateway-test/test-an-unqualified-runtime-is-refused-before-anything-and-read-once`: a launch without
      the key reads no facts. An unqualified runtime is refused with no runtime call. A second gateway launch on the
      same executor does not read the facts again.
   3. `oci-cli-gateway-test/test-a-failed-facts-read-is-read-again-by-the-next-launch`: a first read that fails is
      refused as `:info`, a second launch whose read succeeds qualifies, and a third launch reads nothing more.
   4. `network-test/test-kept-once-read-keeps-only-a-successful-read`: a nil read, then a good one, is read twice;
      a later deref reads nothing.
   5. `network-test/test-concurrent-derefs-make-one-read`: a second deref made while the first read is in progress
      waits on the lock, then both get the first read's facts, read once.
   6. `network-test/test-an-interrupted-wait-on-the-read-throws`: a deref interrupted while it waits on the lock
      throws `InterruptedException` and reads nothing; the first read's facts are kept.
   7. The shared fixtures gain `qualified-facts`, built from Podman's registry entry, which the fake runtime returns.
2. On this head, the 29 dag-executor and 7 model-gateway namespaces the gateway stack touches or relies on pass:
   513 tests, 3969 assertions, 0 failures. Six mutants are each caught: `check-qualified` left out of `prepare`; a
   check that always qualifies; the facts read on every launch; a failed read kept (the earlier `delay`); the facts
   read before the other checks; and `kept-once-read` without its lock.
3. The six new unit tests each run in under 1 ms.
4. Live tests in `projects/miniforge/test/ai/miniforge/dag_executor/gateway_rollback_integration_test.clj`, run on
   this machine's Podman 5.8.3 with `MINIFORGE_LIVE_GATEWAY=1`: 3 tests, 13 assertions, 0 failures. Both live tests
   run the podman CLI and assert nothing on a host without Podman, Docker hosts included. An absence check passes
   only when `podman <kind> exists` exits 1 (`absent?`). Any other exit, such as a timed-out probe's 124, fails it
   with the exit code and stderr in the message.
   1. `test-the-rollbacks-listing-removes-the-capsule-and-leaves-its-sidecar`: a capsule and a sidecar under one
      attempt label. The rollback's listing removes the capsule and leaves the sidecar. It uses the pinned Alpine
      3.19 base already in the store and never pulls, and returns without asserting when that base is absent. Its
      docstring says so.
   2. `test-a-gateway-launch-whose-attach-fails-leaves-nothing`: it first checks this host's facts. It returns
      without asserting when `MINIFORGE_LIVE_GATEWAY` is not 1, and on a host whose facts do not qualify, where the
      launch is refused before it creates anything. Its docstring names both cases. On a qualified host a
      gateway launch reads the live facts, starts the sidecar and creates the capsule, and its attach is then made
      to fail. The test requires `:egress/network-attach-failed` and the created capsule. No capsule,
      sidecar, network or record is left, and the result holds no credential value. It uses a visibly fake key
      and sends no request.
   3. `test-a-failed-probe-is-not-absence`: with the probe stubbed to exit 124, `absent?` is false. A mutant that
      reads any non-zero exit as absence fails it.

   The run used the task and gateway images already in the store. The gateway image build an acquisition runs was
   checked first with `--pull=never --network=none`: every step came from the layer cache and gave the stored
   image's id. The store's images, containers and networks were the same before and after.

   The gateway launch runs only with `MINIFORGE_LIVE_GATEWAY=1`, which CI does not set. The name-filter test does not
   read that variable: it runs wherever the pinned Alpine base is in the local Podman store, and asserts nothing
   elsewhere. A green CI run is not the live run.
5. The live launch failed once, on an earlier base of this branch, with `:egress/gateway-start-failed` in place of
   the attach failure. Run again on that commit, the error was the credential delivery's `exec` finding the
   sidecar stopped. That base predates #3330, so the sidecar's `bb -m ai.miniforge.model-gateway.main` found no
   such namespace and exited. The expectation was right, and the merge of #3676's head, which carries #3330,
   fixed it. The row's failure message now holds the error's code, message and data.

## Deployment Plan

No config change. No caller sets `:model-gateway/backend` until #3265. Once one does, a gateway launch on a runtime
whose facts do not match its registry qualification fails before anything exists, where it used to pass on the
declared capabilities. Today only Podman's measured setup qualifies (§8.1).

## Related Issues/PRs

1. #3575 thread 5068349673: the live qualification this PR adds.
2. #3676: the sidecar's lifetime, which this is stacked on, and #3575, #3582 and #3605 below it.
3. #3265: sets `:model-gateway/backend`; it merges only after this is on main.
4. N11-delta-2 §8.1, EG.45 and Test Obligation 35.

### Follow-up

The facts read uses the fixed 120 s bound (`default-release-timeout-ms`), not the launch's time left. #3561 adds
`network/read-runtime-facts` with a bound. Once it merges, this read takes the launch's time left.

## Checklist

1. [x] Failures are data: `check-qualified` returns a result, and no catch is added.
2. [x] Runtime argv only; no `:runtime/kind` branch. The facts and their accepted values are registry data.
3. [x] Annex A updated in this PR.
4. [x] Live tests run (Testing Plan 4).
