<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): isolated per-capsule network lifecycle

## Overview

Adds the OCI executor's isolated per-capsule network (N11-delta-2 §5.8.2, §5.8.9): a capability check, a create
step that labels the network with the acquisition's ownership id, and a removal that checks that label and never
detaches or removes a container. Podman advertises the new `:network-modes/isolated` capability with
`network create --opt isolate=strict`. The sidecar PR uses these steps in `acquire-environment!` and
`release-environment!`.

## Motivation

The model gateway sidecar must be reachable from its capsule and from nothing else. On Podman 5.8 with netavark,
`isolate=strict` gives a routed network that the default network and other isolated networks cannot reach, while
the capsule keeps its egress. `isolate=true` does not: the default network still reaches it.

## Changes in Detail

1. `oci_cli/network.clj`, new:
   1. `network-name-for`: the capsule's name plus `-net`, so release can name it from the environment id.
   2. `check-isolated`: `:egress/capability-missing` when the runtime does not advertise
      `:network-modes/isolated`.
   3. `create-network!`: `network create`, the registry's `:isolated-network-create` options, and the
      `ai.miniforge.launch-attempt` label.
   4. `remove-network!`: lists the networks labeled with the attempt. A network with the expected name and no
      such label stays and counts as gone. An owned one is removed with `network rm`, without `-f`. A network
      still in use fails with `:egress/network-in-use`, naming its containers; a failed list or removal fails
      with `:egress/network-remove-failed`.
2. `runtime/registry.edn`: Podman advertises `:network-modes/isolated` and declares
   `:isolated-network-create ["--opt" "isolate=strict"]`. Docker does not advertise it until it is checked there.
3. `runtime/messages/en-US.edn`: the five messages these steps return.

## Testing Plan

1. `network-test`, with the runtime CLI stubbed: the name, the capability check for Podman and Docker, the create
   argv, removal of an owned network without `-f`, a foreign network left in place, a network in use, and a
   failed list.
2. Podman behavior behind the flags was checked by hand on Podman 5.8.2/5.8.3: label filters on `network ls`,
   the `network inspect` container template, and `network rm` refusing a network in use (exit 2). The Podman
   conformance test (Test Obligation 31) lands with the sidecar PR.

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
