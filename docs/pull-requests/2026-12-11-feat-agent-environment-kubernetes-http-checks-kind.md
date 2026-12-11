<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(agent-environment-kubernetes): HTTP checks through the provider on a kind cluster

## Overview

For issue #2511, PR 3b, the cluster tests for HTTP checks: a new kind test namespace runs HTTP checks
through the Kubernetes provider, as the provider's own account, against servers and Services an
administrator puts in the environment's namespace, as a consuming application's stack would. It covers
the status a server answers, silence and refusal, unsupported Services, quota, cancel, Service
endpoints and a stand-in network policy for the room.

API surface class 1: in-process EDN, test harness only. Cluster access: none beyond what the test
fixture's administrator account already has. Base branch: #2840
(`fix/agent-environment-kubernetes-check-pod-hardening`), which is stacked on #2829.

## Layer

Test only: `projects/agent-environments/kind`, run by `bb test:kind`. Opt-in; CI never runs it.

## Motivation

The first two parts of 3b were checked on the kind cluster by hand: the check pod's admission, the
readiness gate and the HTTP script in check-pod-shaped pods. Nothing ran an HTTP check through the
provider itself, with its check pods created, read and deleted as the provider's account under the
installed policies. This PR does, and runs the whole kind suite on the newest and the oldest
Kubernetes minor the install accepts.

## Changes in Detail

1. `cluster_target`: `as-provider` runs a kubectl call as the provider's service account, by
   impersonation. `provider_confinement_test` now uses it instead of its own copy.
2. `http_room` (new, harness only): the objects an administrator applies into the environment's
   namespace, all on the provider's pinned busybox image:
   1. `web`: busybox `httpd` on the provider's pinned image, serving a page at `/` and a directory at
      `/sub`;
   2. `hold`, `hang`, `junk`, `frag`, `blank` and `host`: busybox `nc -lk -e` servers. `hold` answers
      `HTTP/1.1 200 OK` and keeps the connection open 30 s; `hang` accepts and never answers; `junk`,
      `frag` and `blank` send a line that is not HTTP, `HTTP/1.1 200 OK` with no line end, or a bare
      CRLF, then keep the connection open; `host` answers `HTTP/1.0 204`, with no reason phrase, only
      when the Host header is `host:80`, else 421;
   3. Services for each, plus `closed` (a port nothing listens on), `empty` (no endpoints), `checks`
      (selecting the check label), `headless` and an ExternalName `external`.

   It also builds the stand-in policy and the pod that fetches the web Service from another namespace.
3. `http_checks_test` (new). Its fixture installs the access, provisions one shared-kernel environment
   as the provider's account, applies the room, and waits until a check reaches `web`, which also
   covers kube-proxy not yet having programmed the Services. The cases:
   1. `web` answers `/` 200, `/missing` 404, `/sub` 302 (not followed) and `/index.html?a=1&b=*` 200;
      `host` answers 204, so the Host header names the Service and port; `hold` answers 200 in under
      10 s with a 20 s timeout; no check pod is left after;
   2. `empty`, `closed` and a Service that does not exist read as not connected; `junk` and `blank`
      read as not connected in under 10 s with a 20 s timeout; `frag` and `hang` with a 3 s timeout
      read as timed out, no sooner than 3 s; `headless` and `external` give `check-unsupported` and
      make no pod;
   3. while a check runs, the `checks` Service's EndpointSlice lists the check pod as not ready;
   4. with a ResourceQuota whose pod count is used up, the check ends as `check-pod-refused`, with
      kubectl's error naming the quota; with the quota removed, the check answers again;
   5. a cancel while a check runs applies both of its steps, leaves no check pod, and the check ends
      early with an anomaly;
   6. a stand-in room policy (see below): the room's web Service is reached from a pod in another
      namespace before it and not after, the negative control; checks from the room's own check pods
      still answer.

## Design Notes

The stand-in policy denies all ingress and egress in the namespace except traffic within it and DNS to
kube-system's DNS pods. It stands in for the room's network policy, which PR 4 decides; it is not that
policy.

Network policy on the kind clusters: kindnet (`kindnetd` v20260820 on 1.37 and v20250512 on 1.30, which
embed kube-network-policies) enforces ingress rules and does not enforce egress rules. On both, with a
deny-all egress policy, a pod still reached another namespace's pod by IP, and a deny-all ingress
policy blocked it. So the negative control tests ingress only: a pod in another
namespace is refused by the room's ingress rule. That check pods keep working under a deny-all egress
rule is not shown on kind; on a cluster whose network plugin enforces egress, the policy's
within-namespace egress rule is what lets a check pod reach its Service, since the policy matches the
pod address after the cluster IP is translated.

The servers run on the provider's pinned busybox image, already on both kind nodes, so the suite needs
no image pull. busybox `httpd` answers a directory without a trailing slash with 302.

Under the stand-in policy, a check of a Service with no endpoints reads as timed out, not as not
connected: kube-proxy rejects the connection, and the policy drops the reject on its way back into
the namespace. Seen by hand on 1.37 with the old and the hardened script alike; without the policy it
reads as not connected at once. The policy case here checks only Services that answer.

## Known Limits

1. Egress rules are not exercised on kind; see above.
2. Kube-proxy timing: a check sent before a new Service is programmed reads as timed out, not refused.
   The fixture waits for `web` to answer before any case runs; the judge's own retry covers this in use.

## Testing Plan

To be filled with the run results.

## Deployment Plan

Nothing deploys.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Builds on #2827, #2829 and #2840 (3b). Next: TCP checks moved
onto the check pod, then image checks (3c).

## Checklist

- [x] HTTP checks through the provider on kind, as the provider's account
- [ ] The kind suite on Kubernetes 1.37 and 1.30
- [ ] CI green, Copilot threads resolved, squash-merged
