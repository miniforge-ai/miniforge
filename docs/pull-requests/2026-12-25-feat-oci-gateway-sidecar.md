<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): start and release the model gateway sidecar

## Overview

Adds `oci-cli.gateway-sidecar`, which runs N11-delta-2 §5.8.9 steps 1 to 3 for one acquisition and releases what
they made: the image id, the program directory, the gate on the sidecar's argv, the gateway network, the sidecar,
the secret's delivery and the ready line. Release reads the gateway's evidence lines and removes the sidecar, the
networks and the program directory, each only when it carries the acquisition's ownership label.
`network/create-network!` now takes the registry option keys the topology names. Stacked on #3342. Nothing calls
`start!` or `release!` yet: the next PR wires them into acquire and release.

## Motivation

The sidecar holds the provider key, so the executor must start it from what was checked, and a start that fails
part way must leave nothing behind. Release must remove only what this acquisition made: a sidecar or network of the
same name from another acquisition stays.

## Changes in Detail

1. `oci-cli/gateway_sidecar.clj`, new:
   1. `start!` takes the ownership id, the capsule's name, the topology, the resolved gateway, the token, the
      program's classpath files and the longest wait for the image build. In order:
      1. `gateway-image/ensure-image!`.
      2. `stage-program!`.
      3. `gateway-gate/check-sidecar` on the argv `gateway/sidecar-run-args` builds.
      4. Then, and only then, each network with the topology's option keys and the ownership label, the sidecar's
         `run`, the delivery of `gateway/secret-bytes` on the stdin of `gateway/deliver-args`, and a wait of at
         most 30 s for the ready line on the sidecar's stdout.

      It returns the record `release!` takes, with the networks the capsule joins after its `run`. On a failure it
      releases that record and returns the failure; a release that fails too goes under the failure's
      `:cleanup` and into its message. On a throw, an interrupt included, it releases the record through
      `resource-cleanup`'s `after-failure!` and the throw propagates. Both releases run with a pending interrupt
      cleared, then restored: an interrupted runtime command returns a failure and leaves the flag set, and with
      it set every later command would end at once.
   2. `stage-program!`: a new directory holding the listed classpath files under `src/` and the gateway's
      configuration as `config.edn`, mode 755 for directories and 644 for files, since the sidecar's user reads it
      and nothing in it is secret. A file missing from the classpath is `:egress/gateway-program-missing`, before
      any directory exists. A throw while the directory is filled removes it and propagates.
   3. `release!`: reads the evidence lines from the sidecar's stdout, then removes the sidecar, found by its name
      and the ownership label together, and each network through `network/remove-network!`. Then it deletes the
      program directory. Every step runs even when one before it fails. A network still in use fails with
      `:egress/network-in-use`.
   4. A failed `run`, delivery or ready wait is `:egress/gateway-start-failed`, with the runtime's stderr. The
      argv holds no secret, so neither does the stderr. The ready wait fails at once when `inspect` reports the
      sidecar stopped; its output is not put in the message, which must hold no part of the credential.
2. `oci-cli/network.clj`: `create-network!` takes the registry flag keys of its options, as
   `gateway-topology/topology` gives them. That is `[:isolated-network-create :gateway-route-metric]` for the
   gateway network.
3. `runtime/messages/en-US.edn`: the start and release messages.

## Testing Plan

1. `gateway-sidecar-test`, against a fake runtime CLI that keeps what it creates with its labels:
   1. The program directory holds the files and the configuration, with the modes above. A missing file is
      refused, naming it.
   2. `start!` creates the network with the route metric and the label, then runs exactly the argv
      `sidecar-run-args` gives, delivers the secret on stdin once, and reads the ready line. No argv holds the
      token or the value. `release!` returns the evidence lines and leaves no sidecar, network or directory.
   3. A failed network create, `run` or delivery, and a gateway that never reports ready, each leave no sidecar
      and no network. A sidecar that stops fails after one state check.
   4. An interrupt while `start!` waits for ready, and a step that throws, leave no sidecar, network or
      directory, and the throw propagates, the interrupt flag with it. A `run` an interrupt ended (exit 130, the
      flag left set, as the real helpers do) is still removed, since the fake ends every command while the flag
      is set, and the flag is set again afterwards. A removal that fails after a failed start is reported under
      `:cleanup` and in the message. A throw while the program directory is filled removes it.
   5. A refused image, or a token the gate finds in the argv, runs no runtime command.
   6. A record with another ownership id removes nothing. A network that cannot be removed fails release, and
      the sidecar and the directory still go.
2. `network-test`: the options follow the keys, in order. 18 tests, 152 assertions with `gateway-sidecar-test`,
   on the JVM. These mutants each failed the tests: no rollback on a throw, the rollback run with the flag set,
   the rollback's failure dropped, no stop check, and no removal on a throw while staging.
3. By hand on Podman 5.8.3, with the program files of #3330 and the declaration of #3311, a fake key, and the
   upstream set by the §5.2 override to a local TLS stub. The stub ran in a container on the gateway network,
   from the gateway image's JDK, with a test certificate the sidecar's bb was told to trust. For this run only,
   the script added a truststore to the program directory and three `-D` options to bb's command.
   1. `start!` took 0.9 s with the image cached. The sidecar ran as 1000:1000, read-only, with
      `no-new-privileges`, on the gateway network only, with 9 env entries, all from its image.
   2. `HEAD /api/hello` got 204 with no `Content-Length`. A `POST /v1/messages` with no auth got 403
      `credential-not-issued`. One with the token, sent with `Upgrade: h2c`, got 403 `upgrade-refused`. One with
      the token over HTTP/1.1 got the stub's 200.
   3. The stub received exactly one request. Its `x-api-key` was the fake key. No `authorization` or `upgrade`
      header arrived, and the token appeared in no header and not in the body.
   4. `release!` returned four evidence lines and removed the sidecar, the network and the program directory.
      The stub was removed before it.

## Deployment Plan

No runtime change: nothing calls `start!` or `release!` yet.

## Related Issues/PRs

1. #3315: the N11-delta-2 §5.8 spec.
2. #3342: the gateway image. This PR is stacked on it.
3. #3334, #3331: the topology, the gate and the launch plan this PR runs.
4. #3325, #3329 and #3330: the gateway program the sidecar runs.
5. #3265: runs the agent CLI in the capsule. The gateway supplies its credential.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Messages through the catalog
- [ ] Every Copilot finding fixed or answered
