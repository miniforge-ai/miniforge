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
waits until it is gone. A cancel now also deletes every check pod in the namespace.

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
2. `check-pod` (new): `ran` runs one `{:pod/image :pod/argv}` in a check pod, timing its wait on the
   clock it is given (`system-clock` in production: `System/nanoTime` and a sleep):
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
      `check-pod-undeleted`, each marked;
   7. `cleared!` deletes every pod labelled `miniforge.ai/readiness-check=true` in a namespace, with
      `--grace-period=1 --wait=true`.
3. `checks`:
   1. `http-script`, run by `sh -c` with its values as arguments, none inside the script. It checks for
      `nc`, `mkfifo`, `sleep` and `head`, then sends `GET <path> HTTP/1.0` with `Host: <service>:<port>`
      and `Connection: close` through `nc <ip> <port>`, in the background, writing into a FIFO in /tmp.
      `head -n 1` reads the first line from the FIFO; `nc` is then killed, so a server that holds its
      connection open after the status line does not hold the check. A watchdog kills `nc` after the
      timeout, in whole seconds. It writes the status code when the line is an HTTP/1.0 or 1.1 status
      line; `miniforge-check-timed-out` when no line came and `nc` was killed (exit 137); otherwise
      `miniforge-check-unanswered`. Without one of the four programs it writes
      `miniforge-check-unsupported`. It exits 0 once it has written, and 1 when it cannot make the
      FIFO. The status line is cut with
      parameter expansions, never split into words, so nothing in it is globbed;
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
   which the check pod is labelled and placed for. `run-check!` gives the call `call-ms`. `cancel!`
   reports two steps: `:step/workload-stopped`, as before, and `:step/check-pods-stopped`, run through
   `cleared!`. That step is applied once the pods are gone; failed when the cancel was refused before
   the delete, or the API refused the delete or it never started; uncertain otherwise, as when the
   wait timed out. The cancel's outcome is applied only when both steps are, so the lifecycle clears a
   call marked `:call/may-still-run?` only once its check pod is gone. The RBAC comments say why the
   provider deletes pods.
5. Messages for `check-pod-refused`, `check-pod-unstarted`, `check-pod-interrupted`,
   `check-pod-undeleted` and `check-probe-failed`. `check-unsupported` now names HTTP checks on a
   headless or ExternalName Service and a check image lacking one of the four programs.
6. Tests: `check_pod_test` (new), `checks_test`, `provider_test`, `readiness_port_test` and
   `settings_test`, and the cancel assertions in `kind_conformance_test`; see the testing plan.

## Design Notes

The result travels in the termination message, not in stdout or the pod log. The provider then needs
only `get` on pods, which it has, and no log read. The script exits 0 once it has written, and 1,
writing nothing, only when it cannot make its FIFO in /tmp. Any other non-zero exit comes from the pod
(out of memory, a kill). `http-result` reports each as `check-probe-failed`, never as anything the
server said.

One request to one address. The script connects to the cluster IP the API gives, never to a name, and
follows no redirect: a 302 is the status 302. The Host header names the Service and port, as a client
inside the namespace would send.

Three bounds end a check. In the pod, the script's watchdog kills `nc` after the check's timeout,
rounded up to whole seconds. The provider stops reading at the window, the timeout plus `check-start-ms`, and
deletes the pod. The pod's `activeDeadlineSeconds` is the same window, so the kubelet ends it even if
the provider is gone. The call itself may take `check-grace-ms` past the window for the create, the
reads and the delete.

Why a FIFO, `head` and the script's own watchdog. In the first version `nc` piped into `head`, under
`timeout`. A server that sent its status line and held the connection open kept `nc` reading, and
the pipeline waited for `timeout`: on the kind cluster such a server took the full 10 s timeout to
read as 200. Killing `nc` once the first line is in needs the line read apart from `nc`. Two
busybox behaviours, seen on the kind cluster with the pinned image, shaped how:

1. ash's own `open` of a FIFO and its `read` builtin end with "Interrupted system call" whenever a
   background child exits, which read as unanswered or timed out at once. An external `head` in a
   command substitution reads the FIFO whole.
2. busybox `timeout` leaves a watchdog process holding the FIFO's write end until the timeout, so a
   refused connection would have waited out the timeout. A subshell of `sleep` and `kill -KILL` holds
   nothing open; once the script exits, the pod's PID namespace ends with it.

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
5. A cancel deletes every check pod in the namespace, so a judge call running on the same lease at the
   time loses its check pod, and that check ends with an anomaly. Cancel stops all work in the room by
   design; see the follow-up below on two judge calls at once.

This PR is where HTTP checks first appear, so on its own it would ship the three gaps below. Each is
fixed in the hardening PR, #2840:

1. A check pod create whose answer was lost, or that failed without a refusal (a server timeout or an
   internal error), is deleted, and when that delete finds no pod the create's anomaly comes back
   unmarked, as `check-pod-refused` saying the check did not run, though the create may still commit
   and its pod run. #2840 merges directly after this PR, before any release.
2. A first line with no line end reads as a status: a server that sends `HTTP/1.1 200 OK` and then
   stalls reads as 200 at the timeout, and one that then closes reads as 200 at once. A fragment that
   is not a status line, cut off at the timeout, reads as unanswered rather than timed out. #2840
   merges directly after this PR, before any release.
3. An empty first line (`\r\n` or `\n`) on a held-open connection reads as timed out at once, since
   the script takes `nc`'s exit 137 from its own kill for the watchdog's; followed by a close, it reads
   as unanswered or timed out depending on which ends `nc` first. #2840 merges directly after this
   PR, before any release.

## Testing Plan

1. Unit tests (`clojure -M:dev:test`) for the component: 118 tests, 621 assertions, no failures.
   `clj-kondo` and the stratum lint are clean.
   1. `check_pod_test`: a pod read until it ends, named by the prefix and a UUID, read and deleted by
      that name, with the deadline and placement asked for; a container that ended is reported even
      if the delete failed; the pod's deadline and the provider's window each give timed out, after
      the delete; a timeout whose delete failed gives the delete's anomaly or `check-pod-undeleted`,
      marked; an image error gives `check-pod-unstarted`; a failed read gives its anomaly; a quota
      refusal gives `check-pod-refused` naming the quota, with no read and no delete; a create that
      never ran makes no other call; a lost create is deleted; an interrupt gives
      `check-pod-interrupted`, marked, deletes without waiting and leaves the flag set; on a fake
      clock, one read per millisecond of a 21 ms window and one at its end, and a pause longer than
      what is left cut to the window's end;
   2. `checks_test`: every mapping of `http-result`, including exits and messages that are not a
      status; the probe's image, argv and Host header; HTTP on a missing, headless or ExternalName
      Service; `call-ms`;
   3. `readiness_port_test`: an HTTP check through the provider, labelled and placed as its namespace
      records, every call after the endpoint read given the timeout, the grace and the start allowance;
   4. `settings_test`: a missing or bad start or poll setting is named;
   5. `provider_test`: a cancel deletes the check pods by their label after the workload's stop, and
      waits; refused or unsent gives failed; a lost answer or a wait that timed out gives uncertain;
      a cancel refused by its guard gives failed for both steps.
2. Unit mutants, each reverted byte-identical: 24 of 24 killed. Three survived the first run (an
   interrupted pause that went on reading, a wait of 0 seconds, and the provider ignoring `call-ms`);
   the tests now count the reads after an interrupt, check `whole-seconds` at 0 ms, and check every
   call's timeout, and those three are killed. The others swapped the deadline and end reads, dropped
   the deadline read, an image error, the interrupt in `settled`, the ended-container rule, the mark on
   an unseen anomaly, the delete's `--wait=false`, the interrupt restored after the delete, the no-delete
   rule for a refused create, the start allowance, and kubectl's error; and in `checks`, statuses from
   0, the exit read after the status, unanswered read as connected, the pod's timeout, the unsupported
   marker, the start allowance in `call-ms`, the port in the Host header, HTTP checks themselves, and the
   headless Service rule; and the isolation level on the target. Ten more ran on the review fixes, all
   killed: the check-pod step read as applied on a guard refusal or always; cancel without the
   delete; the delete before the workload's stop; the delete without `--wait=true`, by the label key
   alone, or without `--ignore-not-found`; a pause not cut to the window; the wait on the JVM's clock
   rather than the one given; and a production pause that never sleeps. 34 of 34 in all.
3. The rendered `http-script` in check-pod-shaped pods on the kind cluster (user 65534, read-only
   root, an emptyDir at /tmp, the pinned image), with only images already on the node; the rendered
   source is byte-identical to the script run. nginx-unprivileged answered `/` with 200, `/missing`
   with 404, and `/index.html?a=1&b=*` with 200, unglobbed, and logged the Host header `web:80`. A
   server that sends `HTTP/1.1 200 OK` and holds the connection 30 s gave 200 in about 1 s under a
   10 s timeout; the first version took the full 10 s. A server that accepts and never answers gave
   timed out at 3 s under a 3 s timeout. A Service with no endpoints, and a port nothing listens on,
   gave unanswered.
4. Mutants of the rendered script on the kind cluster, through the provider's cluster cases, each
   reverted byte-identical: 4 of 4 killed. They dropped the kill of `nc` after `head`, made the
   watchdog never fire within the check, read a killed `nc` as timed out even after a line, and wrote
   the whole rest of the status line in place of the code.
5. Cluster cases for HTTP checks through the provider are in the cluster-test PR, stacked on #2840.
   Their results will be recorded here.

## Deployment Plan

Nothing deploys. The first part's install grants everything this part uses.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Builds on #2809 (PR 3a) and #2827 (3b, first part). Next: the
hardening PR #2840, which merges directly after this PR; then the cluster tests for HTTP checks,
then TCP checks moved onto the check pod, then image checks (3c).

Follow-up, its own question: two judge calls can run at once on one lease, because `admitted!` does not
refuse a second. Whether judge calls on a lease should be serialized is not decided here.

## Checklist

- [x] HTTP checks run in a check pod, deleted after
- [x] Quota and admission refusals reported with the API's reason
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] Cluster cases run against this head
- [ ] CI green, Copilot threads resolved, squash-merged
