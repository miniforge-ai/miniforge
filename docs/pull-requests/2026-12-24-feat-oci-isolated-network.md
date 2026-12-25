<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): isolated per-capsule network lifecycle

## Overview

Adds the OCI executor's isolated per-capsule network (N11-delta-2 §5.8.2, §5.8.9): a qualification check from
the runtime's live facts, a create step that labels the network with the acquisition's ownership id and names
its bridge, and a removal that checks that label, acts on the network's id, and never detaches or removes a
container. Podman advertises the new `:network-modes/isolated` capability with
`network create --opt isolate=strict`, qualified for rootful Podman 5.8.3 or later with netavark. The sidecar
PR uses these steps in `acquire-environment!` and `release-environment!`.

## Motivation

The model gateway sidecar must be reachable from its capsule and from nothing else. On Podman 5.8 with netavark,
`isolate=strict` gives a routed network that the default network and other isolated networks cannot reach, while
the capsule keeps its egress. `isolate=true` does not: the default network still reaches it. That result was
measured on one configuration, so the capability holds only where the runtime's live facts match it: a static
registry entry cannot tell a rootless or older Podman from the one measured.

## Changes in Detail

1. `oci_cli/network.clj`, new:
   1. `network-name-for`: the capsule's name plus `-net`, so release can name it from the environment id.
   2. `bridge-name-for`: `mf`, a role letter and the first ten hex digits of the attempt, at most 13
      characters. netavark turns IPv4 forwarding off on an `--internal` network's bridge, and a later network
      can reuse that bridge name and start without egress (measured on netavark 1.17.2, N11-delta-2 §5.8.2). A
      name the executor chose is never one the runtime allocated.
   3. `runtime-facts`: one `info` call with the registry's template, parsed into the declared fields; nil when
      the output does not parse. The caller reads it once per run.
   4. `check-isolated`: `:egress/capability-missing` when the runtime does not advertise
      `:network-modes/isolated`; `:egress/runtime-unqualified` naming the fact when the facts are unreadable,
      rootless is not an accepted value, the network backend is not, or the version is older than the floor.
   5. `create-network!`: `network create`, the registry's `:isolated-network-create` options, the bridge-name
      option, and the `ai.miniforge.launch-attempt` label.
   6. `remove-network!`: lists the networks labeled with the attempt with their full ids. A network with the
      expected name and no such label stays and counts as gone. An owned one is removed by its id with
      `network rm`, without `-f`, so a network created under the same name after the listing is never touched.
      A failed `rm` lists again: an id that is gone counts as released; one still present and in use fails with
      `:egress/network-in-use`, naming its containers; a failed list or removal fails with
      `:egress/network-remove-failed`. Ok data names the id this call removed, or nil.
2. `runtime/registry.edn`: Podman advertises `:network-modes/isolated` and declares
   `:isolated-network-create ["--opt" "isolate=strict"]`, `:network-bridge-name ["--interface-name"]`, and
   `:isolated-network-qualified`: a `|`-separated `info` template, its fields, the `:accepted` values of each
   field but the version, and `:min-version "5.8.3"`. The accepted values are those of the one setup Test
   Obligation 31 measured, the podman machine: rootful, netavark `1.17.2`, Fedora CoreOS 44 (`fedora`,
   `coreos`, `44`), kernel `7.0.9-205.fc44.aarch64`. `isolate=strict` is enforced by netavark's firewall
   rules, so the host's distribution, kernel and netavark build are part of what was measured; a setup that
   differs in any field is refused until the obligation has run on it and its values are added. A field with
   no accepted values is never qualified. Only release versions qualify: a version with a prerelease or build
   suffix, such as `5.8.3-dev` or `5.9.0-rc.1`, is refused with its own message, since only release builds
   were measured. Distro packages print the plain release (Fedora CoreOS 44's `podman-5.8.3-1` package prints
   `5.8.3`). `info` cannot read netavark's firewall driver (nftables here) or whether firewalld runs (inactive
   here); the spec names these as facts the qualification cannot check. Docker does not advertise the
   capability until it is checked there.
3. `runtime/messages/en-US.edn`: the messages these steps return.

## Testing Plan

1. `network-test`, with the runtime CLI stubbed: the names, version comparison, the facts read from one `info` call
   with an empty field kept in place, qualification for the measured setup and a later release, refusal when any one
   field differs (rootless, backend, netavark build, distribution, variant, distribution version, kernel), for an old,
   prerelease or suffixed version, and for unparseable or failed `info`, the capability check for Docker, the create
   argv, removal of an owned network by id without `-f`, a foreign network left in place, a network in use, a failed
   list, and a network replaced under the same name between the listing and `rm`, which survives while the call
   reports nothing removed.
2. Podman behavior behind the flags was checked by hand on a Podman 5.8.2 client with a 5.8.3 rootful machine and
   netavark 1.17.2: label filters and `--no-trunc` ids on `network ls`, `network inspect` and `network rm` taking an
   id, the `network inspect` container template, `--interface-name`, the `info` template's output
   (`false|netavark|netavark 1.17.2|fedora|coreos|44|7.0.9-205.fc44.aarch64|5.8.3`), and `network rm` refusing a
   network in use (exit 2). The Podman conformance test (Test Obligation 31) lands with the sidecar PR.

## Deployment Plan

No runtime change: no launch calls these steps yet.

## Related Issues/PRs

1. N11-delta-2 §5.8 spec PR (docs/n11-delta-model-gateway).
2. The model-gateway component and backends PRs.

## Checklist

- [x] No branch on `:runtime/kind`; the isolation options are registry data
- [x] Removal checks the ownership label and never forces
- [x] Messages through the runtime catalog
- [ ] Every Copilot finding fixed or answered
