<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): a release with no gateway record removes none of it and names what is left

## Overview

N11-delta-2 §5.8.9 and EG.42: release learns a gateway's ownership id only from the executor's record of the
acquisition. With no record, `release-environment!` now removes nothing of a gateway. It succeeds when no container and
no network has a name the gateway would have, and otherwise fails with `:egress/gateway-unowned`, naming what it found,
for the operator to remove. Stacked on #3575.

## Motivation

The executor records each gateway (#3575) and releases it from that record. A release that found no record
returned as if there were no gateway, which #3575 records as known limit 1. An executor started after the one that
acquired the capsule has no record, so that release reported success whatever was left. EG.42 requires the check,
and #3265 waits for it.

## Changes in Detail

1. `gateway_sidecar.clj`: `check-unowned` takes the capsule and the names its gateway would have. It lists every
   container name (`ps -a --format {{.Names}}`) and every network name (`network ls --format {{.Name}}`) and matches
   each whole. A runtime's name filter can match part of a name: Docker's `network ls --filter name=` does. It returns
   nil when nothing matches, `:egress/gateway-unowned` with `:containers` and `:networks` when something does, and
   `:egress/gateway-release-failed` when either listing fails. It stops and removes nothing. A line with several names
   separated by commas counts each (`names-listed`).
2. `gateway_acquire.clj`: `release!` with no record and no attempt, as `release-environment!` calls it, returns
   `check-unowned`'s result for `topology/expected-names`. With an attempt, from an acquire's own cleanup, it is
   unchanged: nil and no check when that launch recorded none. A sidecar start that fails removes what it made itself,
   and the attempt names only this launch.
3. Messages: `:gateway/unowned` and `:gateway/unowned-unlisted`.
4. Every OCI release, gateway or not, now makes these two listings, each bounded by the release timeout. A listing
   that fails fails the release, since §2.3 lets release report success only when nothing of the acquisition remains.
   `merged-release` keeps the capsule's outcome first: a failed capsule release stays the result, with the check's
   failure under `[:error :data :model-gateway]`.
5. Annex A's naming bullet says what a release with no record does.
6. `oci_cli_test`, `oci_cli_security_gate_test` and `session_mount_test` release an OCI executor with stop and remove
   faked. Each now fakes `check-unowned` too, so no test reaches the runtime CLI.

## Testing Plan

1. New tests:
   1. `gateway-sidecar-test/test-with-no-record-a-gateways-names-are-found-and-nothing-is-removed`: on the fake
      runtime, a started gateway whose record is lost gives `:egress/gateway-unowned` naming its sidecar and network,
      and nothing is stopped or removed. Once released through its record, the check finds nothing.
   2. `gateway-sidecar-test/test-the-no-record-check-matches-whole-names-and-fails-on-a-failed-listing`: names that
      only contain an expected one do not count, a comma-joined line counts each name, and a failed `ps` or
      `network ls` gives `:egress/gateway-release-failed`.
   3. `oci-cli-gateway-test/test-a-release-with-no-gateway-record-removes-the-capsule-and-names-what-remains`: the
      check's failure is the release's result, and the capsule is stopped and removed. A second release of a gateway
      already released checks the names and succeeds.
   4. `gateway-acquire-test/test-release-forgets-only-a-released-gateway` and
      `oci-cli-gateway-test/test-a-launch-without-the-key-gets-no-gateway` check which releases run the check and with
      which names.
2. 29 dag-executor test namespaces, the gateway's with `dir-trust-test` and `throwables-test`, the OCI executor's
   with `environment-deadline-test`, `session-mount-test`, `executor-test`, `interface-test` and the host
   executors': 419 tests, 2416 assertions, 0 failures. A wrapper
   around the runtime runner recorded each of the check's listings that no test faked: none. Project tests
   `environment-deadline` and `oci-output`, on fake runtimes, `dir-trust-id-integration` and
   `acquisition-interrupt-integration`: 30 tests, 155 assertions, 0 failures. The slowest new test takes 8 ms.
3. Mutants, each caught by a failing test:
   1. `release!` with no record and no attempt returns nil without the check.
   2. Networks left out of what the check found.
   3. A name counted when it only contains an expected one.
   4. A failed listing counted as an empty one unless both fail.
   5. The check also run for an acquire's own cleanup, with an attempt.
   6. A comma-joined line taken as one name.
4. No live runtime check. The local Podman store has no gateway image, and none is built or pulled for this PR.

## Deployment Plan

No config change. No caller sets `:model-gateway/backend` until #3265.

Behavior change: every OCI release, gateway or not, now lists containers and networks. If either listing fails, a
release that used to succeed fails with `:egress/gateway-release-failed`. After an executor restart, a release of a
capsule whose gateway is still present removes the capsule but fails with `:egress/gateway-unowned` until an operator
removes the gateway's container and network.

## Known Limits

1. Release still removes the capsule by its name, not by its ownership label, as Annex A's naming bullet records.

## Related Issues/PRs

1. #3575: the gateway's record and its release, which this is stacked on.
2. #3348: the sidecar's start and release.
3. #3265: sets `:model-gateway/backend`; it merges only after this is on main.
4. N11-delta-2 §5.8.9, EG.42 and conformance item 34.

## Checklist

1. [x] Failures are data: `check-unowned` returns a result or nil, and no catch is added.
2. [x] Runtime argv only; no `:runtime/kind` branch. `ps --format` and `network ls --format` are common to Docker,
   Podman and nerdctl, and `network.clj` already lists networks with `--format`.
3. [x] Messages come from the catalog.
4. [x] Annex A updated in this PR.
5. [ ] Run against a live runtime (Testing Plan, 4).
