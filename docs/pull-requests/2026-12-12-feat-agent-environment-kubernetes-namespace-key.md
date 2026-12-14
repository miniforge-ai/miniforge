<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): issue a namespace key to the workload

## Overview

The repository can use its own deployment tool inside an environment. The provider
creates a local account and gives only the workload a rotating Kubernetes API token.
The controller gates issuance on the live provision grant.

## Layer

Kubernetes provider, installation policy and provider tests after #2856 and #2858.

## Motivation

The application tool needs to reconcile objects in one room without the provider
account, an external kubeconfig or credentials in the environment request.

## Changes in Detail

- Require shared-kernel default placement, no sidecars and explicit API endpoints.
  Bind the local account only after quota, local traffic, DNS and API egress policies
  have been created. Stop on any failed step. Ordinary requests retain the old pod.
- Match every bootstrap object's room UID label and the workload and binding names
  against the live namespace UID at admission. Use a projection with the service
  account's default audience, CA and namespace. Its token lasted one hour here;
  the lease-deadline change (#2912, item 2) cut it to 600 seconds. Project a kubeconfig with
  the local context, namespace and token file path. Never request token data
  from the controller. Readiness check pods have no projection.
- Verify cluster and namespace identity on withdrawal. Confirm the binding is gone
  before reporting success. The controller checks the grant at work boundaries.
  It does not poll idle leases. Release removes the whole namespace.

## Testing Plan

Check invalid API targets, unsupported placement, ordinary pods, every bootstrap
failure and the rendered key. On disposable K3s, install access and provision as the
restricted provider. Check projected files without printing credentials, verify local
deployment rights, reject a stale handle, withdraw twice and verify teardown.
The committed native test copies a Linux kubectl executable into the disposable
workload and checks the current namespace, denial in default and withdrawal through
the mounted kubeconfig. Set `MINIFORGE_ROOM_TEST_KUBECTL` to an absolute path to
a trusted Linux binary for the node architecture if the local kubectl is unsuitable.
With the Cilium policy CRD present, the test installer adds the scoped API rule below.

## Deployment Plan

1. Use a cluster with an enforcing network plugin and the standard kube-dns selector.
   Set `:kubernetes/room-api` in the provider settings. Supply the IPv4 address and
   TCP port of the Kubernetes Service and each API backend seen by the network plugin.
   For example, replace both documentation addresses in this EDN before use.

   ```clojure
   {:kubernetes/room-api [{:ip "192.0.2.10" :port 443}
                          {:ip "192.0.2.11" :port 6443}]}
   ```

2. Run `install-access!` as installer before using the confined provider. Supply a
   pinned workload image containing the repository's tool. Set CPU requests and memory limits
   on its Deployments and Jobs. The room's aggregate limits include the workload and
   checks. CPU, memory and ephemeral storage share the configured ceilings.
   A LimitRange supplies 500m CPU and 256Mi of ephemeral storage per container
   when the repository omits those limits. Configure the defaults and object counts in
   `:kubernetes/room-limits` in provider.edn. Default limits must fit the aggregate ceilings.
3. Request `:environment/namespace-key? true` on both the request and authoritative
   grant scope. The provider sets `KUBECONFIG` to the mounted config file. Verify
   access and isolation on the target CNI before accepting a tenant stack.
4. To roll back, stop new keyed acquires, release existing rooms, remove the API
   settings and reinstall the previous provider policies and roles.

### Cilium

On the disposable K3s node with Cilium 1.20.5, the IP rules alone left the client
waiting for the API. An operator added the following CiliumNetworkPolicy **in the
new room namespace** before running the client. Use the actual API backend port.
The provider and room account do not have permission to create this rule.

```yaml
apiVersion: cilium.io/v2
kind: CiliumNetworkPolicy
metadata:
  name: key-api
spec:
  endpointSelector:
    matchLabels:
      miniforge.ai/namespace-key: "true"
  egress:
    - toEntities: [kube-apiserver]
      toPorts:
        - ports:
            - port: "6443"
              protocol: TCP
```

## Related Issues/PRs

Part of #2511. Follows #2838, #2856 and #2858. The concurrent two-tenant Tilt
acceptance gate is separate.

## Checklist

- [x] Test bootstrap and default-off behavior.
- [x] Verify issuance, revocation and cleanup on disposable K3s v1.37.3+k3s1.
  The initial hosted probes copied the Linux kubectl client into the workload.
  [Flannel](https://github.com/miniforge-ai/miniforge/actions/runs/49062352615/job/150916663837)
  passed all 24 assertions and
  [Cilium with the rule above](https://github.com/miniforge-ai/miniforge/actions/runs/49062820471/job/150918169258)
  passed all 25. The client could deploy locally, could not deploy in default and
  lost local access after withdrawal. Both runs left zero fixture namespaces.
