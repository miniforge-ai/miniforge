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
fixture's administrator account already has. Base branch: main, after #2829 and #2840.

## Layer

Test only: `projects/agent-environments/kind`, run by `bb test:kind`. Opt-in; CI never runs it.

## Motivation

The first two parts of 3b were checked on the kind cluster by hand: the check pod's admission, the
readiness gate and the HTTP script in check-pod-shaped pods. Nothing ran an HTTP check through the
provider itself, with its check pods created, read and deleted as the provider's account under the
installed policies. This PR does. The whole kind suite was run on the newest and the oldest Kubernetes
minor the install accepts; see Testing Plan.

## Changes in Detail

1. `cluster_target`: `as-provider` runs a kubectl call as the provider's service account, by
   impersonation. `provider_confinement_test` now uses it instead of its own copy.
2. `http_room` (new, harness only): the objects an administrator applies into the environment's
   namespace, all on the provider's pinned busybox image:
   1. `web`: busybox `httpd` on the provider's pinned image, serving a page at `/` and a directory at
      `/sub`;
   2. `hold`, `lf`, `slow`, `hang`, `junk`, `frag`, `blank`, `cut` and `host`: busybox `nc -lk -e`
      servers. `hold` answers `HTTP/1.1 200 OK` and keeps the connection open 30 s; `lf` answers
      `HTTP/1.0 200 OK` with LF line ends; `slow` answers 200 after 3 s; `hang` accepts and never
      answers; `junk`, `frag` and `blank` send a line that is not HTTP, `HTTP/1.1 200 OK` with no line
      end, or a bare CRLF, then keep the connection open; `cut` sends `HTTP/1.1 200 OK` with no line end
      and closes; `host` answers `HTTP/1.0 204`, with no reason phrase, only when the request line is
      `GET /q?a=1&b=* HTTP/1.0` and the Host header is `host:80`, else 421;
   3. Services for each, plus `closed` (a port nothing listens on), `empty` (no endpoints), `checks`
      (selecting the check label), `headless` and an ExternalName `external`.

   It also builds the stand-in policy and the pod that fetches the web Service from another namespace.
3. `http_checks_test` (new). Its fixture installs the access, provisions one shared-kernel environment
   as the provider's account, applies the room, and waits until a check reaches `web`. That shows
   kube-proxy has programmed `web` only; a later Service it has not programmed yet reads as timed out,
   which fails a case rather than passing it. The cases:
   1. `web` answers `/` 200, `/missing` 404, `/sub` 302 (not followed) and `/index.html?a=1&b=*` 200;
      `host` answers 204 to `/q?a=1&b=*`, so the request line carries the path and query as given and
      the Host header names the Service and port; `lf` and `slow` answer 200 with a 10 s timeout;
      `hold` answers 200 in under 15 s with a 20 s timeout; no check pod is left after;
   2. `empty`, `closed` and a Service that does not exist read as not connected; `junk`, `blank` and
      `cut` read as not connected in under 15 s with a 20 s timeout; `frag` and `hang` with a 3 s
      timeout read as timed out, between 3 s and 15 s; `headless` and `external` give
      `check-unsupported`, and no check pod is left;
   3. while a check runs, once the check pod's container runs, the `checks` Service's EndpointSlice
      lists that pod, by its `targetRef`, as not ready in at least one read, and as ready in none of the
      reads taken about a second apart until the check ends;
   4. with a ResourceQuota whose pod count is used up, the check ends as `check-pod-refused`, with
      kubectl's error naming the quota; with the quota removed, the check answers again;
   5. a cancel once the check pod's container runs applies both of its steps, leaves no check pod, and
      the check ends early with an anomaly;
   6. a stand-in room policy (see below): a pod in another namespace fetches the room's web Service
      before it; with it, the fetch fails three times in a row, the negative control, and checks from
      the room's own check pods still answer; once it is deleted, the fetch succeeds again before the
      next case.

## Design Notes

The stand-in policy denies all ingress and egress in the namespace except traffic within it and DNS to
kube-system's DNS pods. Those are the rules of the room's network policy (`room/resources`,
`:step/room-network`), which the provider applies only to a namespace with a key; this fixture's
environment has no key, so the case applies the same rules itself, under another name.

Network policy on the kind clusters: kindnet (`kindnetd` v20260820 on 1.37 and v20250512 on 1.30, which
embed kube-network-policies) enforces ingress rules and does not enforce egress rules. Seen by hand
with kubectl, in two scratch namespaces on each cluster, outside this suite: with a deny-all egress
policy on the client's namespace, a busybox `wget` still reached a server pod in the other namespace by
IP; with a deny-all ingress policy on the server's namespace, it did not. So the negative control
tests ingress only: a pod in another namespace is refused by the room's ingress rule. That check pods
keep working under a deny-all egress rule is not shown on kind; on a cluster whose network plugin
enforces egress, the policy's within-namespace egress rule is what lets a check pod reach its Service,
since the policy matches the pod address after the cluster IP is translated.

The servers run on the provider's pinned busybox image. In these runs it was already on the kind
nodes; nothing in the suite loads it, so a cluster without it pulls it. busybox `httpd` answers a
directory without a trailing slash with 302.

Under the stand-in policy, a check of a Service with no endpoints reads as timed out, not as not
connected: kube-proxy rejects the connection, and the policy drops the reject on its way back into
the namespace. Seen by hand on 1.37, with the rendered script in a check-pod-shaped pod in a scratch
namespace, with the old and the hardened script alike; without the policy it reads as not connected at
once. The policy case here checks only Services that answer.

## Known Limits

1. Egress rules are not exercised on kind; see above.
2. Kube-proxy timing: a check sent before a new Service is programmed reads as timed out, not refused.
   The fixture waits for `web` to answer before any case runs; the judge's own retry covers this in use.
3. Not run on kind: an oversized first line (the container is killed out of memory, which reads as
   `check-probe-failed`), a line that ends just as the watchdog fires, a malformed status line, and
   check pod ends such as an image error or an interrupt. The unit tests in #2829 and #2840 cover how
   each is read.
4. Without `MINIFORGE_KIND_*` set, every case is skipped and the namespace passes with no assertions,
   as the other kind namespaces do; the counts below show the cases ran.

## Testing Plan

All runs used podman kind clusters: Kubernetes 1.37 (`kindest/node` v1.37.0) and 1.30 (`kindest/node`
v1.30.13, pinned by digest), each with only images already on its node.

1. The whole kind suite, `bb test:kind`, at 01585c012, before the review fixes below: 33 tests, 234
   assertions, no failures, on each cluster (about 18 minutes each).
2. `http_checks_test` alone, at 6c9b1d6a0, after the review fixes and the merge of #2840's head: 6
   tests, 44 assertions, no failures, on each cluster (about 4 minutes each). The other kind
   namespaces do not load `http_room`, and the review fixes touch nothing else.
3. The whole kind suite at 780be57ac, after merging main with #2829 and #2840 (02d5dbd14): 35 tests,
   315 assertions on each cluster (about 21 minutes each). The only failures, 9 on each cluster, were
   in `room_key_test`'s leased-key test, which came with main (#2866). That test copies a Linux kubectl
   into the workload, from `MINIFORGE_ROOM_TEST_KUBECTL` or the PATH, and the runs had neither: the
   host's kubectl is a macOS binary. Its first failure says so; the 8 after it are the access checks
   that need the binary. Rerun alone at 780be57ac with each kind node's own `/usr/bin/kubectl`, copied
   out of the node's container: 1 test, 33 assertions, no failures, on 1.37 and on 1.30.
4. `http_checks_test` at 8233fee18, with the cancel case waiting for the check pod's container to run
   (Copilot review): 6 tests, 44 assertions, no failures, on 1.37. The 1.30 cluster was
   removed after the runs above, so this change ran on 1.37 only.
5. `http_checks_test` after 8233fee18, with the endpoint case reading the endpoints each second until
   the check ends rather than stopping at the first read (Copilot review), on 1.37 only: 6 tests, 44 assertions,
   no failures.
6. Kind mutants on 1.37, each reverted byte-identical, each killed. Mutants 1 to 3 ran against the
   cases before 8233fee18, mutant 4 against the cancel case as fixed there, and mutant 3 again against
   the endpoint case as fixed after it:
   1. the watchdog firing after 1 s whatever the timeout: `slow` times out, `frag` and `hang` end
      before their 3 s timeout, and the cancel finds no running check (4 failures);
   2. the query cut from the request line: `host` answers 421 in the status and policy cases (2);
   3. the check pod without its readiness gate: its endpoint reads as ready (1, and 1 against the
      fixed endpoint case);
   4. a cancel that deletes no check pod: the pod stays, the check is no anomaly, and it runs its full
      timeout (3). The case before the fix fails on it too. No mutant here tells the two apart: the fix
      closes a race in which the cancel could find the pod still Pending.
7. A fresh reviewer read the diff before the first push. Fixed from its findings: the endpoint case
   matched any endpoint, not the running check pod; the negative control passed on one failed fetch;
   the policy's removal was not awaited; LF-only, late and closed-fragment answers, and the request
   line, were not exercised; bounds of 10 s were tight against a 20 s failure; the doc claimed a
   "no pod made" and an image on every node that the cases do not show. Not changed: the `frag` and
   `hang` lower bound, which the `slow` case now backs, and the vacuous pass without a cluster, which
   all kind namespaces share (Known Limits).

## Deployment Plan

Nothing deploys.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Builds on #2827, #2829 and #2840 (3b). Next: TCP checks moved
onto the check pod, then image checks (3c).

## Checklist

- [x] HTTP checks through the provider on kind, as the provider's account
- [x] The kind suite on Kubernetes 1.37 and 1.30
- [x] The kind suite on merged main, after #2829 and #2840
- [ ] CI green, Copilot threads resolved, squash-merged
