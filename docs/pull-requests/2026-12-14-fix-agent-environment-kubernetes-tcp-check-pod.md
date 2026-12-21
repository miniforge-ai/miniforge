<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment-kubernetes): run TCP checks in a check pod

## Overview

For issue #2511, after 3b: a TCP readiness check now runs in a check pod of its own, from the pinned
`:kubernetes/check-image`, as an HTTP check already does. Before, it ran `nc` in the environment's
workload container, so a workload image without `nc` (a Debian base image, for one) read every TCP
check as not connected, whatever the Service did.

API surface class 1: in-process EDN. Cluster access: none new; the check pod is the one HTTP checks
already create. The kind cases use the room from 3b's kind tests (#2933).

## Layer

Provider adapter: `components/agent-environment-kubernetes` (`checks`, the `provider` namespace doc,
messages), the kind tests in `projects/agent-environments/kind`, and one line of #2933's PR doc.

## Motivation

A TCP check ran `nc -z` under `bounded-script` in the workload container. The workload image is the
consuming application's choice. On an image without `nc`, `nc` failed to start, the script exited
non-zero, and the check read as not connected: a false negative that no change to the Service could
fix, and that looked the same as a refused connection. Running the check from the provider's pinned
image removes the workload image from the answer.

## Changes in Detail

1. `checks/tcp-script` (new): checks for `nc` and `sleep`, runs `nc -z -n` to the Service's cluster IP
   and port, and writes one marker to the termination log: `connected-marker` (new) once it connected,
   `timed-out-marker` once a watchdog killed `nc` at the timeout, `unanswered-marker` when `nc` failed
   before then (a refusal, or an unreachable host), or `unsupported-marker` without `nc` or `sleep`.
   Like `http-script`, the watchdog makes a file before its kill, and only that file means timed out.
   The termination log path, the watchdog's file, `http-script`'s FIFO and the watchdog itself are
   named constants both scripts use (`termination-log`, `expired-file`, `response-fifo`, `watchdog`);
   `http-script`'s text is unchanged, byte for byte.
2. `checks/ran`: the TCP arm runs `tcp-script` through `check-pod/ran`, as the HTTP arm runs
   `http-script`; both go through `probed` (new), which builds the pod's argv and runs the pod.
   `pod-kinds` now holds `:check/tcp`, so `call-ms` gives a TCP call the check pod's start allowance.
3. `checks/http-result` is renamed `pod-result` and reads `connected-marker` as connected; its
   docstring now names the timed-out arm. The TCP arm of `checks/result`, which read an exec's exit as
   connected, is removed: only command checks exec.
4. Messages: `check-unsupported` names the check image's programs for a TCP check, and no longer the
   workload's; `check-probe-failed` names any check's pod, not only an HTTP check's.
5. Docstrings: the `checks` and `provider` namespace docs, `unanswered-marker`, `probe-failed`, `result`
   and `ran` say where each kind of check runs: TCP and HTTP checks in check pods, command checks in the
   workload container.
6. Tests:
   1. unit: a TCP check makes one check pod create and no exec, with the pinned image and argv
      `sh -c tcp-script sh <seconds> <cluster IP> <port>`; the connected and unanswered markers read
      as connected and not connected, and the connected marker with a non-zero exit as
      `check-probe-failed`; the call budget includes the start allowance; the TCP cases of the
      workload-exec tests are removed;
   2. kind: the room gains a `drop` server and `drop-policy`, a NetworkPolicy that admits no ingress
      to it, which only the new case applies. `test-a-tcp-check-connects-from-a-check-pod` checks
      that `web` and `hang` connect; `closed`, `empty` and a missing Service do not; `drop` connects
      before the policy, the control; with the policy applied, a check pod is seen while `drop` is
      checked, and the check, retried until the policy takes effect, reads as timed out with a 6 s
      timeout, between 6 s and 18 s; the policy is deleted; and no check pod is left. The time taken
      includes the check pod's create, start and delete, so the lower bound fails only a watchdog that
      fires well before the timeout; the upper bound fails one that never fires, which would end at
      the pod's 21 s deadline. The case's timeouts, bounds and poll counts are named constants. The
      check pod poll runs in a future of its own, so the check ends before the policy is deleted even
      when the poll fails.
7. Corrections to #2933, which merged first:
   1. its PR doc's case 3 line said the check pod's endpoint reads as not ready in every read; the case
      checks that it reads as not ready in at least one read and as ready in none, and the line now
      says so;
   2. in `http_checks_test`, the `sampled` docstring says the second's pause comes after each sample,
      and the local `running?` in `started-check-endpoints`, which keeps endpoints whose pod has a ready
      container, is renamed `ready?`, and its docstring says so;
   3. `answer` and the cancel case use the new `check-timeout-ms` and `check-pod-polls` in place of the
      same literals.

## Design Notes

A TCP check now needs a check pod, so it costs a pod create, counts against the namespace's pod quota
with `:kubernetes/check-limits`, and has `:kubernetes/check-start-ms` to start. A full quota reads as
`check-pod-refused`; like every provider anomaly, it ends the judge's reading, as for HTTP. The
timeout is rounded up to whole seconds, as for HTTP; the workload path counted milliseconds. The
connection comes from the check pod, not the workload pod, so a room network policy has to admit
check pods to the Service, as it already must for HTTP checks. A TCP call may now last its timeout
and `:kubernetes/check-start-ms`, so a check run with the judge's last seconds can end that much past
the judge's deadline, as an HTTP check already can.

The two scripts still each spell their preflight loop and their timed-out-or-unanswered tail. Both
name markers from layer 0, so as shared defs they would sit in layer 1, the scripts in layer 2 and
`ran` in a fourth layer (SL003). Sharing them needs the scripts in a namespace of their own.

busybox `nc` in the pinned image accepts `-z` and `-n`, and exits 1 for a refusal and 0 once it
connected; checked in that image under podman before the change. `sleep` is an ash builtin there, so
the `sleep` half of the preflight matters only for another `:kubernetes/check-image`.

## Known Limits

1. A refusal that comes as the watchdog fires may read as timed out, as for `http-script`. A
   connection that comes as it fires reads as connected or timed out, never as not connected.
2. A workload image without `nc` is not run on kind: the suite's workload image is busybox, so the
   old path would also connect to `web` and `hang` there. The unit test shows a TCP check makes no
   exec in the workload container, and the kind case shows the check pod, which is what removes the
   workload image from the answer.
3. Script edits are caught only by the kind cases, which CI does not run; the unit tests compare the
   pod's argv with `tcp-script` itself.
4. The preflight checks only that `nc` exists. A `:kubernetes/check-image` whose `nc` lacks `-z` or
   `-n` makes every TCP check read as not connected: the false negative this PR removes from the
   workload image, moved to that image. The pinned image's busybox `nc` has both.
5. With Linux's default SYN retries, `nc` gives up on a dropped connection after about two minutes.
   A check timeout above that reads as not connected rather than timed out when the network drops the
   connection. The classifier fails both alike, so the verdict does not change.

## Testing Plan

1. Unit: every `agent-environment-kubernetes` and `agent-environment` test namespace, 349 tests and
   1670 assertions before and after the merge of main, and 349 tests and 1670 assertions after the review fixes; no
   failures.
2. Kind: `http_checks_test` on podman kind clusters, 7 tests and 52 assertions on Kubernetes 1.37 and
   1.30 before the merge of main and on 1.37 after it, and 7 tests and 52 assertions on 1.37 after the review fixes;
   no failures. The 1.30 cluster was deleted after the first runs.
3. Unit mutants, each reverted byte-identical, 6 of 6 killed: the TCP arm running `http-script`; no
   start allowance for TCP; the connected marker not read; read as not connected; the pod's argv
   without the timeout; the TCP arm back in the workload container. After the review fixes, `probed`
   building the argv without the whole-second timeout, run against `checks-test` only: killed
   (2 failures).
4. Kind mutants on 1.37, each reverted byte-identical, 2 of 2 killed: a connection read as not
   connected (3 failures); the watchdog's file not read, so `drop` reads as not connected (1).
5. A fresh reviewer read the diff before the first push. Fixed from its findings: the `drop` case had
   no control, did not show a check pod, and had a lower bound that pod start could satisfy; no unit
   case read the connected marker with a non-zero exit; two docstrings overstated what
   `unanswered-marker` and the cluster IP mean. It also found the `provider` namespace doc stale; that
   fix waited for #2942, which removed the stratum hazard an edit to `provider.clj` set off, and is in
   item 5. It found no fault in the code path or the script.
6. A second fresh reviewer read the merged diff. Fixed from its findings: map values and a multi-line
   `let` function in `ran` (now `probed`); the shared paths and the watchdog as named constants; the
   kind case's bare timeouts, bounds, poll counts and policy name; the overstated lower bound and the
   "any other anomaly" line; the `pod-result` and `started-check-endpoints` docstrings; a drop-case
   poll failure leaving the check running past the policy's delete; and Known Limits 4 and 5. The
   script and `http-script` text are unchanged byte for byte, checked by evaluating the old and new
   defs. Not changed: the repeated preflight loop and tail (Design Notes), and the literals in
   #2933's other cases, which this PR does not touch.

## Deployment Plan

Nothing to deploy. Each TCP check makes one short-lived pod in the environment's namespace.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Follows #2829 and #2840 (check pods), #2942 (`room-setup`)
and #2933 (3b's kind tests). Next: image checks (3c).

## Checklist

- [x] Unit tests and mutants
- [x] Kind on 1.37 and 1.30
- [ ] CI green, Copilot threads resolved, squash-merged
