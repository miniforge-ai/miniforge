<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment-kubernetes): check pods: settle uncertain creates and harden the HTTP read

## Overview

For issue #2511, PR 3b: three gaps Copilot found in #2829, the PR that first runs HTTP checks, fixed
here so #2829 stays under the 600-line budget. This PR merges directly after #2829, before any
release.

1. A check pod create whose answer was lost is now always reported as one whose pod may still run.
2. The HTTP script accepts a status only from a first line ended by LF or CRLF.
3. The HTTP script reports timed out only when its watchdog fired, not whenever `nc` died by a kill.

API surface class 1: in-process EDN. No new cluster access. Base branch: #2829
(`feat/agent-environment-kubernetes-http-checks`).

## Layer

Adapter: `agent-environment-kubernetes`. Opt-in, in the `agent-environments` project.

## Motivation

Each gap gave the judge a wrong reading:

1. Lost create. `check-pod/ran` deleted the pod after a create whose answer was lost, and when the
   delete answered, even with `--ignore-not-found` and no pod there, it returned the create's anomaly
   unmarked. The create could still commit after that delete and leave a check pod running that no
   result reports. Found by trace.
2. Unterminated line. A server that sends `HTTP/1.1 200 OK` with no line end, then stalls, read as 200:
   `head -n 1` returns the fragment once the watchdog kills `nc`, and command substitution drops the
   missing newline, so the script could not tell a fragment from a line. Reproduced on the kind cluster
   with the pinned image: 200 at the 5 s timeout.
3. Bare CRLF. A server that sends `\r\n` and holds the connection read as timed out at once: the script
   kills `nc` after `head` returns, and it took `nc`'s exit 137 from that kill for the watchdog's.
   Reproduced on the kind cluster.

## Changes in Detail

1. `check-pod`:
   1. `unseen`, shared by `settled` and `ran`, marks an anomaly `:call/may-still-run?`;
   2. `ran` branches on `cluster/created-outcome`, the rule `provider/namespace-outcome` applies to a
      lost namespace create: a lost answer is uncertain even when the name then reads absent. For an
      uncertain create it deletes the pod, then returns the create's anomaly marked, whatever the
      delete answered. A refused or unsent create still runs nothing; an applied one is read and
      settled as before.
2. `checks/http-script`:
   1. `head`'s command substitution appends `.` after the line, so the line keeps its LF. Only a line
      that ends in LF, or CRLF, is checked as a status line; the LF, then a CR, are cut before the
      match;
   2. the watchdog makes `/tmp/expired` before it kills `nc`. Without a status line, the script
      writes `miniforge-check-timed-out` only when that file exists, else
      `miniforge-check-unanswered`. `nc`'s exit is no longer read, and the script no longer waits for
      it;
   3. the watchdog is killed before `nc`, which narrows the window where a line that ended just as
      the watchdog fired reads as timed out.
3. `checks/unanswered-marker`'s docstring says "before its timeout".

What each response shape gives now:

1. a status line ended by LF or CRLF: the status, at once;
2. no line end before the timeout (a fragment, a lone CR, a server that never answers, a status line
   sent too slowly): timed out, at the timeout;
3. a refused or closed connection, an empty or malformed line ended by LF, or a fragment followed by a
   close, all before the timeout: unanswered, at once.

## Design Notes

A lost create stays marked even when the delete removed a pod. Telling "no pod" from "pod deleted"
would mean reading the delete's output, and a cancel deletes every check pod by its label, which
clears such a pod.

The watchdog's file, not an exit code, decides timed out, since `nc` dies by `kill -KILL` on both
paths. The file is in the pod's emptyDir at /tmp, where the FIFO already is.

A first line of any size is read whole by `head`. A line too large for the check pod's memory limit
ends the container out of memory, which `http-result` reports as `check-probe-failed`, never as a
status.

## Known Limits

1. A line that ends just as the watchdog fires can read as timed out: the file may be made between
   `head` returning and the watchdog's kill. Both readings are not ready.

## Testing Plan

1. Unit tests (`clojure -M:dev:test`) for the component: 118 tests, 621 assertions, no failures;
   `clj-kondo` and the stratum lint are clean. `check_pod_test` has a create whose answer was lost, or
   that failed otherwise, then a delete that found no pod: the create's anomaly, marked, after one
   delete. The script is shell, so its behaviour is tested on the kind cluster.
2. Unit mutants, each reverted byte-identical: the lost create's anomaly left unmarked, and its pod not
   deleted. Both killed.
3. The rendered script in check-pod-shaped pods on the kind cluster (user 65534, read-only root, an
   emptyDir at /tmp, the pinned image), with only images already on the node; the rendered source is
   byte-identical to the script run:
   1. answered at once: busybox `httpd` 200; `HTTP/1.1 200 OK` held open 200 in about 1 s; `HTTP/1.0
      200 OK` with LF only 200; a 200 status line of about 200 KB 200; a status line sent one byte a
      second, under a 25 s timeout, 200 at 16 s;
   2. timed out at the 5 s timeout: a server that never answers; `HTTP/1.1 200 OK` with no line end;
      a lone CR; the status line sent one byte a second;
   3. unanswered at once: `\r\n` held open; `HTTP/1.1 200 OK` then a close; a port nothing listens on;
      a Service with no endpoints, with no network policy in the namespace.
4. Cluster cases through the provider, in the next PR (stacked on this one): RESULT.
5. Mutants of the script on the kind cluster: RESULT.

## Deployment Plan

Nothing deploys.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Fixes three Copilot threads on #2829: the lost create
(4892763829), the unterminated status line (4892763909), and the timeout read from `nc`'s exit
(4892763944). Builds on #2827 and #2829. Next: the cluster tests for HTTP checks, stacked on this PR.

## Checklist

- [x] A lost create reported as may still run
- [x] A status only from a line ended by LF or CRLF
- [x] Timed out only when the watchdog fired
- [ ] Cluster cases run against this head
- [ ] CI green, Copilot threads resolved, squash-merged
