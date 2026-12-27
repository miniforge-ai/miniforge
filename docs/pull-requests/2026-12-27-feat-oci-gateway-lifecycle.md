<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): an OCI acquisition starts and releases its model gateway

## Overview

An OCI acquisition whose env-config names `:model-gateway/backend` now runs N11-delta-2 §5.8.9's lifecycle. It
refuses what the gateway cannot serve before anything exists, starts the gateway sidecar before the capsule,
creates the capsule with the gateway's URL and a run token in place of the credential, and attaches the capsule to
the gateway network. Release removes the capsule, then the sidecar and its network, and returns the gateway's
evidence. A launch without the key is unchanged. No caller sets the key yet; #3265 does. Annex A says what an
acquisition now does.

## Motivation

PR #3265 runs a governed run's agent CLI inside its capsule, where no provider credential reaches it. The operator
chose a run-scoped gateway token: the provider key stays outside the capsule, in a per-capsule sidecar, and the
capsule holds only a token. The earlier PRs built the gateway program (#3325, #3329, #3330), the network (#3316),
the launch plan's gateway env (#3331), the topology (#3334), the image (#3318, #3342), and the sidecar's start,
release and drain (#3348, #3376). Nothing in the acquire path called them. This PR does.

### Condition on #3265

1. The wiring in #3265 must set the key for every governed run whose agent CLI runs in the capsule, and must refuse
   to launch an agent CLI in a capsule whose acquire record has no gateway. Fail closed. Never fall back to a raw key
   or to no credential.
2. The EG.42 PR (known limit 1) must be on main before #3265 merges.

## Changes in Detail

1. `oci-cli/gateway-acquire`, new:
   1. `prepare`: for a launch with `:model-gateway/backend`, the refusals before anything exists, in order: an
      executor with no gateway records (`:egress/gateway-unrecorded`), `gateway/resolve-gateway`'s, the profile's
      capabilities, then its topology. On success, the env-config the security gate checks and what `start!` takes,
      with a new token (§5.8.3 item 1). Without the key, the env-config unchanged.
   2. `gateway-env-config`: the keys `launch/build-launch-plan` reads (#3331): the credential names, the capsule's
      gateway URL and token, the sidecar's name for `NO_PROXY`, the runtime's own `NO_PROXY`, and the provider
      variables. Its `:env` loses every credential name the backend reads, so the env-config that the gate,
      `create-container` and the record see holds no credential value.
   3. `start!`: starts the sidecar (`gateway-sidecar/start!`) and records it under the capsule's name before the
      capsule exists, so a release by environment id, the abandoned acquire's included, finds it.
   4. `attach!`: joins the capsule to each network the record names (`:capsule-attach`) after `create`.
   5. `release!`: releases the recorded gateway after its capsule and forgets the record once released, so a failed
      release can be retried. A failed acquire passes its attempt, and a record of another attempt stays: a second
      acquire of the same name must not release the first acquisition's gateway.
   6. `merged-release`: the release result. Both released: the capsule's data with the gateway's evidence. A failed
      capsule release stays the result, with the gateway's outcome under `[:error :data :model-gateway]`.
   7. `image-wait-ms`: the gateway image build's bound, the acquisition's timeout.
2. `oci-cli`: the executor record gains `gateways`, an atom the factory creates. `acquire-environment!` calls
   `prepare` first, before the task image build, so a refusal costs no build, and gates its env-config. It starts
   the gateway after the session directory is claimed and attaches the capsule before bootstrap. Each failure path
   after the sidecar starts releases it after the capsule. `release-environment!` releases the gateway after the
   capsule, whether or not the capsule's release succeeded. A record built without `gateways`, as tests do, refuses a
   gateway launch.
3. `oci-cli/network`: `connect!`, `network connect`, failing with `:egress/network-attach-failed`.
4. Messages `:network/attach-failed` and `:gateway/unrecorded`. `dag-executor` depends on `model-gateway` for the
   program files the sidecar mounts. Each project that includes `dag-executor` (data-foundry, miniforge-core,
   miniforge-tui) gains the component too. Without it, `poly check` fails with error 107 for those projects, and their
   jars would lack the files the executor copies into the sidecar. With this first JVM caller, `poly check` no longer
   prints warning 207 for model-gateway in the miniforge project.
5. N11-delta-2 Annex A:
   1. The model gateway bullet opens with what an acquisition with the key does, in place of "No acquisition creates
      a gateway". It names the new callers: `gateway_acquire.clj` requires `gateway_topology.clj` and
      `gateway_sidecar.clj`, calls `start!`, `release!` and `connect!`, and reads the `:claude` backend's `:gateway`
      map. Its sentence on `components/model-gateway` now says that each project with `dag-executor` lists it and
      `gateway_acquire.clj` requires it, in place of "no brick requires it".
   2. The agent credentials bullet says that only `gateway-env-config` sets the launch plan's `:model-gateway/*`
      keys, in place of "No code sets those keys yet".
   3. The registry bullet says that `prepare` calls `check-capabilities` for a gateway launch. `check-isolated` is
      still called only by tests.
   4. The naming and release bullet says that release removes the capsule, then its recorded gateway, and that only
      an acquisition with the key creates a network or a sidecar.

### Known limits

1. A release that finds no record removes nothing of the gateway, as §5.8.9 requires, but does not yet look for a
   sidecar or network with an expected name and fail with `:egress/gateway-unowned` (EG.42). That check makes two
   runtime listings on every OCI release, gateway or not, and existing tests release through the factory executor,
   so they would call the real runtime CLI. It follows in its own PR, which fakes those listings, and that PR must
   be on main before #3265 merges.
2. `:restricted` is refused (`:egress/capability-missing`), as #3334 records.
3. The sidecar runs `ai.miniforge.model-gateway.main`, which #3330 adds along with its entry in `program-files`.
   Until #3330 is on main, a sidecar started from this branch has no entry point to run, so `start!` fails
   (`:egress/gateway-start-failed`) before any capsule exists. No caller sets the key until #3265, which needs #3330
   on main first.

## Testing Plan

1. `gateway_acquire_test.clj`, one function at a time: `prepare`'s refusals in order and the env-config it gives
   the gate, checked against the real launch plan; a new token for each acquisition; the record `start!` keeps; the
   networks `attach!` joins; which record `release!` releases and forgets; `merged-release`'s four cases.
2. `oci_cli_gateway_test.clj`, the executor's acquire and release, with the gate and the launch plan real and each
   runtime step faked. `gateway_fixtures.clj` holds what both files share:
   1. The order: task image, sidecar, capsule, attach, then at release the capsule, then the sidecar, with the
      evidence on the release result.
   2. Refusals create nothing. `:none` and an executor without records are refused before the task image build. A
      provider variable in the launch env is the gate's refusal, after the build.
   3. A sidecar that does not start creates no capsule. A create that fails or throws, or an attach that fails,
      releases the sidecar after the capsule. A failed acquire leaves another acquisition's gateway of the same name.
   4. A capsule not removed still releases its gateway. An acquire abandoned at its deadline that finishes ok is
      released, the gateway included.
   5. The fake value reaches no plan, no `create-container` argument, no record, no result, no gateway record and
      nothing printed. The resolved value is a closure, which prints as an object.
3. `network_test.clj`: `connect!`'s argv and its failure.
4. On this head, the 22 dag-executor namespaces this branch touches or relies on pass: 275 tests, 1783 assertions.
   The project tests that drive an OCI acquire against a fake runtime (`environment_deadline_integration_test`,
   `oci_output_integration_test`) pass: 27 tests, 86 assertions. Tests that call a real runtime were not run, since
   they could build images. The slowest new test takes 30 ms. Eight mutants of the wiring are each caught: the
   gateway release dropped from `release-attempt!`, from the `removing-unless-ok` cleanup and from
   `release-environment!`; the attach skipped; the image build and the gate run after a refusal; a failed start
   ignored; the env-config not replaced, which leaves the credential in the capsule env; and a factory without
   `gateways`.
5. A probe against this machine's rootful Podman 5.8.3 ran on an earlier version of this work, which carried #3330's
   gateway program and predates the task image build in the acquire. It used a local stub upstream and a visibly fake
   key, and removed everything it created:
   1. `:none` is refused and leaves nothing.
   2. Acquire took 2.7 s. The capsule is on `<c>-net` and Podman's default network; its env has no
      `ANTHROPIC_API_KEY`, `ANTHROPIC_BASE_URL=http://<c>-gateway:8790` and a 43-character token.
   3. A request through the gateway got `200`, and the stub saw the fake key in `x-api-key` and no bearer. A wrong
      token got `403` with `credential-not-issued`.
   4. Release took 6.7 s and returned two evidence lines. The value is in no result, and no record or resource is
      left.

   It has not been rerun on this head, which lacks #3330's entry point (known limit 3), and the gateway and task
   images are not built on this machine now.

## Deployment Plan

No caller sets `:model-gateway/backend` until #3265's wiring, so no run changes on merge.

## Related Issues/PRs

1. #3265, which sets the key, under the condition above.
2. #3376, the drain, which this branch is stacked on, and #3348, the sidecar's start and release.
3. #3331, the launch plan's gateway env, and #3334, the topology.
4. #3330, the gateway program and its entry point, whose program files the sidecar mounts (known limit 3).

## Checklist

1. [x] Apache header on new Clojure sources.
2. [x] Messages through the catalog.
3. [x] Anomalies returned as data; throws only where the acquire already rethrows.
4. [x] Test descriptions in "given … → …" form.
5. [ ] CI green.
6. [ ] Copilot review addressed.
