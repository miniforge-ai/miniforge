<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): the model gateway's topology and sidecar gate

## Overview

Adds two checks that run before the model gateway sidecar's networks or containers exist (N11-delta-2 §5.8.2,
§5.8.4, §8.1): the gateway's networks for the launch's network profile, with the profile refusals and capability
checks, and the security gate on the sidecar's `run` argv. Stacked on #3331. The sidecar lifecycle that runs them
comes in the next PR.

## Motivation

The sidecar holds the provider key (operator decision, 2026-12-24), so its launch must be checked before anything
is created, and a launch the gateway cannot serve must fail closed. The gate reads the argv the executor will run,
so a later change to how the argv is built cannot weaken the sidecar without the gate refusing it.

## Changes in Detail

1. `oci_cli/gateway_topology.clj`, new:
   1. `launch-profile`: `:standard` when a governed launch gives no profile.
   2. `topology`: under `:standard`, one gateway network (`<capsule>-net`) created isolated with a raised route
      metric and a bridge name from the ownership id; the sidecar on it alone; the capsule on the runtime's
      default network, joining the gateway network after `run`. `:none` gives `:egress/gateway-needs-network`, and
      `:full` or any other profile `:egress/profile-forbidden`.
   3. `check-capabilities`: `:standard` needs `:network-modes/isolated` and `:network-attach`. `:restricted` also
      needs `:network-modes/internal`, which no runtime advertises until Test Obligation 1 passes on it, so a
      `:restricted` gateway launch fails closed with `:egress/capability-missing`. §5.8.2's `:restricted`
      topology stays in the spec for the change that qualifies internal networks.
   4. `expected-names`: the sidecar and network names release looks for when it has no record.
2. `oci_cli/gateway_gate.clj`, new. `check-sidecar` parses the `run` argv into flags, image and command, and
   refuses, naming each rule and never a value or token. Every flag is read by name in both its `--flag value`
   and `--flag=value` forms, and a registry flag such as `--read-only-tmpfs=false` must be parsed exactly once
   with its value, so a token displaced into another flag's value or the command, or a later override, fails.
   Podman's boolean flags, `--http-proxy` and `--read-only-tmpfs` among them, take no separate value: in
   `--http-proxy false` the gate reads `false` as the image, as Podman does.
   1. a flag the gate does not know, in either form;
   2. `--privileged`, `--cap-add`, `--device`, or a `--security-opt` other than `no-new-privileges`;
   3. a missing `--cap-drop=ALL`, a `--read-only` that is absent or not enabled, a missing `no-new-privileges`,
      anything but one numeric non-root user across `--user` and `-u`, or a `--memory`, `--cpus` or
      `--pids-limit` that is not given exactly once with the registry's default;
   4. any mount but the program directory read-only and the secret tmpfs with its options, any `--mount`, or a
      `--read-only-tmpfs=false` that is missing, displaced or overridden;
   5. networks other than the topology's sidecar networks;
   6. a published port;
   7. an image that is not the expected `sha256:` id, or a missing `--pull=never`;
   8. any `-e`, `--env`, `--env-file` or `--env-host`, or an `--http-proxy=false` that is missing, displaced or
      overridden;
   9. an 8-byte substring of the token or value in any argv element.

   It also runs the capsule's `plan-security` on the argv's own image and host mounts, with the program directory
   the only allowlisted path, and any finding refuses, a review or a warning included.
3. `oci_cli/gateway.clj`:
   1. `sidecar-run-args` takes the sidecar's networks as a list.
   2. `https-url?` now also refuses an upstream override whose port is 0 or above 65535; no port, or one from 1 to
      65535, passes. `URI` parses any digits as the port, so the check from #3331 let such an override through, and
      every request would then fail at the gateway. This corrects #3331's `https-url?`. It sits here because #3331
      is at its size limit. §5.8.1 and the `:gateway/upstream-invalid` message state the port rule.
4. `runtime/registry.edn`: Podman advertises `:network-attach` and declares `:gateway-route-metric`
   (`--opt metric=200`).
5. `runtime/messages/en-US.edn`: the refusal messages, and the port rule in `:gateway/upstream-invalid`.
6. `specs/normative/N11-delta-2-egress-control.md`, Annex A: the registry bullet says Podman declares
   `:network-attach`, that `check-capabilities` joins `check-isolated` with no caller but tests, that
   `check-sidecar` reads the sidecar's flags as `sidecar-run-args` does, and that only `topology` names
   `:gateway-route-metric`; the model gateway bullet names `topology` and `check-sidecar`, whose namespaces nothing
   but their tests requires, and that only the gateway's own namespaces and tests require `oci_cli/gateway.clj`, since
   `gateway_topology.clj` does.

## Testing Plan

1. `gateway-topology-test`: the `:standard` topology, the `:none` and `:full` refusals with their text, every
   option the topology names present in Podman's registry flags, `:restricted` refused for lacking
   `:network-modes/internal`, a missing `:network-attach` refused, and the expected names.
2. `gateway-gate-test`: the executor's own argv passes; each rule refuses an argv that breaks it, an added flag or a
   dropped one; `--pid=host`, a second user under either alias, `--read-only=false` added or in place of
   `--read-only`, `--read-only-tmpfs=true` or `--http-proxy true` added, and either registry flag moved into a
   label's value or the command each refuse, as does either registry flag split from its value; a dropped limit, or
   a second `--memory`, `--cpus` or `--pids-limit`, refuses; root, an image by name, and the program directory given
   as `--mount` in place of `-v` refuse; a refusal names its
   rules and holds no part of the token or value; a host path outside the allowlist and a runtime without
   `:rootless` refuse through the capsule gate. These tests build the argv with Podman's registry flags only. Podman
   is the only runtime that advertises `:network-modes/isolated`, so it is the only one that can launch a gateway.
   Another runtime needs its own argv test before it gains that capability, since its flag overrides change the argv
   the gate reads.
3. `gateway-test`, `registry-test` and `network-test` pass unchanged apart from the network list. `gateway-test`
   adds the port rows: an override with port 0, or with port 99999 and a path, is refused with
   `:egress/gateway-upstream-invalid`, and one with port 8443 is accepted with the port kept. A mutant that drops the
   port condition fails the tests.
4. By hand on Podman 5.8.3, with alpine:3.19 containers removed afterwards: a container on the default network and
   a second routed network gets two default routes of metric 100, attached at `run` or by `network connect`; with
   `--opt metric=200` on the second network the default network's route is used, the container on that network
   alone still reaches HTTPS outside, and a default-network container still cannot reach it.

## Deployment Plan

No runtime change: nothing calls these checks yet.

## Related Issues/PRs

1. #3315 — N11-delta-2 §5.8 spec, including the route metric.
2. #3331 — the gateway launch plan; this PR is stacked on it.
3. #3316 — isolated networks.
4. #3265 — runs the agent CLI in the capsule; the gateway supplies its credential.
5. #3359, merged — put Annex A on main; each gateway PR updates it for what it adds.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Messages through the catalog
- [ ] Every Copilot finding fixed or answered
