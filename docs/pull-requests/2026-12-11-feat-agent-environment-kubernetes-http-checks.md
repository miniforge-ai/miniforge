<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): run HTTP readiness checks in a check pod

## Overview

For issue #2511, PR 3b, second of two parts: the Kubernetes provider runs HTTP readiness checks. Each
check runs in a check pod of its own, from the pinned `:kubernetes/check-image`, in the environment's
namespace. The pod sends one HTTP/1.0 GET to the Service's cluster IP and writes the status it got to
its termination message. The provider reads the pod until its container ends, then deletes it and
waits until it is gone.

API surface class 1: in-process EDN. Cluster access: pod create, get and delete in each environment
namespace; the first part added delete. Base branch: the first part, #2827
(`feat/agent-environment-kubernetes-check-pods`).

## Layer

Adapter: `agent-environment-kubernetes`. Opt-in, in the `agent-environments` project.

## Motivation

After PR 3a, `run-check!` returns `check-unsupported` for HTTP checks. The judge cannot tell whether a
web service answers until the provider runs them. Running the request in the workload container would
need an HTTP client in the requester's image, and the workload could interfere with it. A check pod
needs nothing from the requester's image, and nothing in the workload can reach into it.

## Changes in Detail

1. Settings, both required, with defaults in `provider.edn`:
   1. `:kubernetes/check-start-ms`, default 15000: how long a check pod has to start before the check's
      own timeout counts;
   2. `:kubernetes/check-poll-ms`, default 200: how often the provider reads the pod.
2. `check-pod` (new): `ran` runs one `{:pod/image :pod/argv}` in a check pod:
   1. it names the pod `check-` and a random UUID, so a check's own name never reaches the pod name;
   2. the window is the check's timeout plus `check-start-ms`, measured on the provider's monotonic
      clock from before the create, and also the pod's `activeDeadlineSeconds`, rounded up;
   3. a create the API refuses, on quota, admission or anything else, is `check-pod-refused` with
      kubectl's exit and error, and nothing is read or deleted. A create whose answer was lost, or
      that failed another way, is deleted, then its anomaly given;
   4. it reads the pod every `check-poll-ms`. The answer: `{:pod/timed-out? true}` once the pod's
      deadline passed (status reason `DeadlineExceeded`) or the window did; the container's exit code,
      termination message and reason once it ended; `check-pod-unstarted` while the container waits on
      `ErrImagePull`, `ImagePullBackOff`, `ErrImageNeverPull`, `InvalidImageName` or
      `CreateContainerConfigError`; a failed read's anomaly; `check-pod-interrupted` once an interrupt
      ended a pause;
   5. it then deletes the pod with `--grace-period=1` and waits until it is gone. With the thread's
      interrupt set it deletes without waiting, and sets the interrupt again;
   6. a container that ended is reported whatever the delete did. Any other answer is reported only
      once the pod is gone. Otherwise the pod may still run: an anomaly is marked
      `:call/may-still-run?`, and a timeout becomes the delete's anomaly, `check-pod-interrupted`, or
      `check-pod-undeleted`, each marked.
3. `checks`:
   1. `http-script`, run by `sh -c` with its values as arguments, none inside the script. It checks for
      `timeout`, `nc`, `head` and `tr`, then sends `GET <path> HTTP/1.0` with `Host: <service>:<port>`
      and `Connection: close` through `timeout -s KILL <seconds> nc <ip> <port>`, and keeps the first
      line of the answer. It writes the status code when that line is an HTTP/1.0 or 1.1 status line;
      `miniforge-check-timed-out` when `timeout` killed `nc` (exit 137); otherwise
      `miniforge-check-unanswered`. Without one of the four programs it writes
      `miniforge-check-unsupported`. It always exits 0. `set -f` keeps the words of the status line,
      which the script splits, from globbing;
   2. `http-result` maps the pod's end: a status from 100 to 599 to `:result/status`; unanswered to
      `:result/connected? false`; timed out to `:result/timed-out? true`; unsupported to
      `check-unsupported`. Any other end, a non-zero exit or another message, is `check-probe-failed`
      with the exit code and reason, never a status;
   3. `reached`, shared by TCP and HTTP checks, reads the Service's cluster IP from the API. A missing
      Service has not connected and nothing runs; a headless or ExternalName Service is
      `check-unsupported`;
   4. `call-ms`: a check's call may take its timeout plus `check-grace-ms`, plus `check-start-ms` for a
      check that runs in a pod of its own.
4. `provider`: the target passed to a check also carries the isolation level the namespace records,
   which the check pod is labelled and placed for. `run-check!` gives the call `call-ms`.
5. Messages for `check-pod-refused`, `check-pod-unstarted`, `check-pod-interrupted`,
   `check-pod-undeleted` and `check-probe-failed`. `check-unsupported` now names HTTP checks on a
   headless or ExternalName Service and a check image lacking one of the four programs.
6. Tests: `check_pod_test` (new), `checks_test`, `readiness_port_test` and `settings_test`; see the
   testing plan.

## Design Notes

The result travels in the termination message, not in stdout or the pod log. The provider then needs
only `get` on pods, which it has, and no log read. The script exits 0 every time, so a non-zero exit
can only come from the pod (out of memory, a kill), which `http-result` reports as
`check-probe-failed` rather than as anything the server said.

One request to one address. The script connects to the cluster IP the API gives, never to a name, and
follows no redirect: a 302 is the status 302. The Host header names the Service and port, as a client
inside the namespace would send.

Three bounds end a check. In the pod, `timeout -s KILL` stops `nc` after the check's timeout, rounded
up to whole seconds. The provider stops reading at the window, the timeout plus `check-start-ms`, and
deletes the pod. The pod's `activeDeadlineSeconds` is the same window, so the kubelet ends it even if
the provider is gone. The call itself may take `check-grace-ms` past the window for the create, the
reads and the delete.

Timing seen on the kind cluster: from create to the result, 0.3 s for an answer. A check sent while
kube-proxy has not yet programmed a new Service reads as timed out, not refused, since nothing answers
at that IP yet. The judge retries a verdict that is not ready, which covers it.

Quota. Check pods count against the namespace's quota: one pod, with the check limits as requests and
limits. When the quota is full the create is refused, and the check ends as `check-pod-refused` naming
the API's reason, which ends the judge's call with that anomaly.

Contract for image checks (3c), recorded here because they will run in the same kind of pod:

1. a requester's check image that cannot be pulled gives a not-ready verdict, not an anomaly that ends
   the call. HTTP checks use only the pinned check image, so here an image error ends the call as
   `check-pod-unstarted`;
2. check images run as user and group 65534, non-root, on a read-only root filesystem with every
   capability dropped, with a writable emptyDir at /tmp, and with the cluster's default
   `imagePullPolicy`.

## Known Limits

1. A status written just before the window ends can read as timed out if the pod's status reaches the
   API after the window.
2. TCP checks still run in the workload container, so a workload image without `nc` reports not
   connected. Moving them onto the check pod is the next PR.
3. Each check makes and deletes one pod. A judge that runs many HTTP checks makes that many pods, one at
   a time.
4. A check pod that cannot be scheduled, or is evicted before its container ends, reads as timed out at
   the window; only image errors end the wait early.

## Testing Plan

1. Unit tests (`clojure -M:dev:test`) for the component: 116 tests, 609 assertions, no failures.
   `clj-kondo` and the stratum lint are clean.
   1. `check_pod_test`: a pod read until it ends, named by the prefix and a UUID, read and deleted by
      that name, with the deadline and placement asked for; a container that ended is reported even
      if the delete failed; the pod's deadline and the provider's window each give timed out, after
      the delete; a timeout whose delete failed gives the delete's anomaly or `check-pod-undeleted`,
      marked; an image error gives `check-pod-unstarted`; a failed read gives its anomaly; a quota
      refusal gives `check-pod-refused` naming the quota, with no read and no delete; a create that
      never ran makes no other call; a lost create is deleted; an interrupt gives
      `check-pod-interrupted`, marked, deletes without waiting and leaves the flag set;
   2. `checks_test`: every mapping of `http-result`, including exits and messages that are not a
      status; the probe's image, argv and Host header; HTTP on a missing, headless or ExternalName
      Service; `call-ms`;
   3. `readiness_port_test`: an HTTP check through the provider, labelled and placed as its namespace
      records, every call after the endpoint read given the timeout, the grace and the start allowance;
   4. `settings_test`: a missing or bad start or poll setting is named.
2. Unit mutants, each reverted byte-identical: 24 of 24 killed. Three survived the first run (an
   interrupted pause that went on reading, a wait of 0 seconds, and the provider ignoring `call-ms`);
   the tests now count the reads after an interrupt, check `whole-seconds` at 0 ms, and check every
   call's timeout, and those three are killed. The others swapped the deadline and end reads, dropped
   the deadline read, an image error, the interrupt in `settled`, the ended-container rule, the mark on
   an unseen anomaly, the delete's `--wait=false`, the interrupt restored after the delete, the no-delete
   rule for a refused create, the start allowance, and kubectl's error; and in `checks`, statuses from
   0, the exit read after the status, unanswered read as connected, the pod's timeout, the unsupported
   marker, the start allowance in `call-ms`, the port in the Host header, HTTP checks themselves, and the
   headless Service rule; and the isolation level on the target.
3. The rendered `http-script` in check pods on the kind cluster, with only images already on the node:
   nginx-unprivileged answered `/` with 200, `/missing` with 404, and `/index.html?a=1&b=*` with 200,
   unglobbed, and logged the Host header `web:80`; a server that accepts and never answers gave
   timed out at 2.8 s under a 2 s timeout, measured from the create; a Service with no endpoints gave
   unanswered.
4. Cluster cases for HTTP checks through the provider are in the next PR, stacked on this one. They run
   against this head before either part of 3b merges, and their results will be recorded here.

## Deployment Plan

Nothing deploys. The first part's install grants everything this part uses.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Builds on #2809 (PR 3a) and #2827 (3b, first part). Next: the
cluster tests for HTTP checks, then TCP checks moved onto the check pod, then image checks (3c).

Follow-up, its own question: two judge calls can run at once on one lease, because `admitted!` does not
refuse a second. Whether judge calls on a lease should be serialized is not decided here.

## Checklist

- [x] HTTP checks run in a check pod, deleted after
- [x] Quota and admission refusals reported with the API's reason
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] Cluster cases run against this head
- [ ] CI green, Copilot threads resolved, squash-merged
