<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment-kubernetes): check pods: settle uncertain creates and harden the HTTP read

## Overview

For issue #2511, PR 3b: three gaps Copilot found in #2829, the PR that first runs HTTP checks, fixed
here so #2829 stays under the 600-line budget, and a fourth of the same kind found in review. This PR
merges directly after #2829, before any release.

1. A check pod create whose answer was lost, or that failed without a refusal, is now always reported
   as one whose pod may still run.
2. The HTTP script accepts a status only from a first line ended by LF or CRLF.
3. The HTTP script reports timed out only when its watchdog fired, not whenever `nc` died by a kill.
4. A successful kubectl call that printed no JSON object gives an `output-unparseable` anomaly instead
   of a throw or an empty answer, and a check pod create answered that way counts as uncertain.

API surface class 1: in-process EDN. No new cluster access. Base branch: #2829
(`feat/agent-environment-kubernetes-http-checks`).

## Layer

Adapter: `agent-environment-kubernetes`. Opt-in, in the `agent-environments` project.

## Motivation

Each gap gave the judge a wrong reading:

1. Lost create. `check-pod/ran` deleted the pod after a create whose answer was lost, or that failed
   without a refusal (a server timeout or an internal error), and when the delete answered, even with
   `--ignore-not-found` and no pod there, it returned the create's anomaly unmarked, the second kind as
   `check-pod-refused` saying the check did not run. The create could still commit after that delete
   and leave a check pod running that no result reports. Found by trace.
2. Unterminated line. A server that sends `HTTP/1.1 200 OK` with no line end, then stalls, read as 200:
   `head -n 1` returns the fragment once the watchdog kills `nc`, and command substitution drops the
   missing newline, so the script could not tell a fragment from a line. Reproduced on the kind cluster
   with the pinned image: 200 at the 5 s timeout.
3. Bare CRLF. A server that sends `\r\n` and holds the connection read as timed out at once: the script
   kills `nc` after `head` returns, and it took `nc`'s exit 137 from that kill for the watchdog's.
   Reproduced on the kind cluster.
4. Unparseable output. `cluster/parsed` threw on output that is not JSON from a call that exited 0, so
   a check pod read answered that way left `ran` with no delete, and other callers threw too. Found by
   the pre-push review; the same uncertain-create class as the first gap.

## Changes in Detail

1. `check-pod`:
   1. `unseen`, shared by `settled` and `unconfirmed!`, marks an anomaly `:call/may-still-run?`;
   2. `unconfirmed!` handles a create the API did not confirm and did not refuse, whose pod may exist:
      it deletes the pod, whatever the delete answers, then gives the runner's anomaly, or the new
      `check-pod-unconfirmed` with kubectl's error ("...; the pod may exist and run until it is deleted
      or its deadline passes, so the check's result is unknown"), marked;
   3. `ran` branches on `cluster/created-outcome`, the rule `provider/namespace-outcome` applies to a
      lost namespace create: a lost answer is uncertain even when the name then reads absent. Each arm
      calls one helper, as `languages/clojure` asks of dispatch arms: `unconfirmed!` for an uncertain
      create. A refused or unsent create still runs nothing (but see Known Limits on `AlreadyExists`);
      an applied one is read and settled as before.
      `check-pod-refused` now means only a refusal; its message drops "or failed to create it" and
      keeps "the check did not run".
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
4. `cluster/parsed` gives the new `output-unparseable` for a successful call whose output is not a
   JSON object: not JSON, by a slingshot `try+` at this boundary; empty; or JSON such as `null`, a
   number or a list. Every caller reads `-o json`, which prints an object on success. What each caller
   does with it:
   1. `check-pod/ran`: a create answered that way is uncertain: the pod is deleted, then the anomaly is
      given marked;
   2. `check-pod/awaited`: a pod read answered that way ends the wait with the anomaly, after the
      delete;
   3. `access/managed-namespaces`: the anomaly, never an empty list;
   4. `enforcement/failure`: the anomaly, with no dry run, when the check's namespace create is
      answered that way;
   5. the provider's `observe-state`: the anomaly, never an empty namespace;
   6. the provider's provision, with no code change: the answer holds no UID, so the namespace create
      is uncertain, which the lifecycle recovers;
   7. `cluster/namespace-identity`, with no code change: a read that names no kube-system is
      `cluster-read-failed`;
   8. `cluster/pod-state`, with no code change: a pod that cannot be read is not ready, as its
      docstring says.

   On output that is not JSON, each of the last three threw before; on empty output each gave the same
   answer as now.

What each response shape gives now:

1. a status line ended by LF or CRLF: the status, at once;
2. no line end before the timeout (a fragment, a lone CR, a server that never answers, a status line
   sent too slowly): timed out, at the timeout;
3. a refused or closed connection, an empty or malformed line ended by LF, or a fragment followed by a
   close, all before the timeout: unanswered, at once.

## Design Notes

A lost create stays marked even when the delete removed a pod. Telling "no pod" from "pod deleted"
would mean reading the delete's output, and a cancel deletes every check pod by its label, which
clears such a pod once its create has committed. A pod whose create commits after that delete ends at
its own `activeDeadlineSeconds`, the check's window.

The watchdog's file, not an exit code, decides timed out, since `nc` dies by `kill -KILL` on both
paths. The file is in the pod's emptyDir at /tmp, where the FIFO already is.

A first line of any size is read whole by `head`. A line too large for the check pod's memory limit
ends the container out of memory, which `http-result` reports as `check-probe-failed`, never as a
status.

## Known Limits

1. A line that is not a status line and ends just as the watchdog fires can read as timed out: the file
   may be made between `head` returning and the script's kill of the watchdog. Both readings are not
   ready. A status line `head` has read wins over the file.
2. A cancel's label delete sees only the check pods that exist when it lists them. A lost create that
   commits later is not deleted by it; its `activeDeadlineSeconds`, the check's timeout plus
   `:kubernetes/check-start-ms` rounded up to a second, bounds how long that pod runs.
3. When the enforcement check's namespace create is answered with no JSON object, the
   namespace may exist under a generated name the check never learns, so it is not deleted.
4. Two parses outside `parsed`, `access/server-version` and `cluster/runtime-class-scheduling`, still
   throw on output that is not JSON from a call that exited 0. On JSON that is not an object, the first
   gives `server-unsupported` and the second reads the class as one with no scheduling of its own.
   Both run during the install, which makes no check pod; they are not changed here.
5. `parsed` reads the first JSON value and ignores text after it, so an object followed by other text
   is read as that object.
6. `cluster/refused?`, unchanged here, reads `AlreadyExists` as a refusal. A check pod's name is random,
   so that answer could only come from a create retried after its first attempt committed; the pod
   would then run unreported until its deadline. Not seen; the rule is shared with other creates.

## Testing Plan

1. Unit tests (`clojure -M:dev:test`) for the component: 120 tests, 643 assertions, no failures;
   `clj-kondo` and the stratum lint are clean. `check_pod_test`:
   1. a create whose answer was lost, or that failed without a refusal, then a delete that found no
      pod or failed: the create's anomaly or `check-pod-unconfirmed`, marked, after one delete;
   2. gaps a pre-push review found in #2829's tests, closed here: a window of 16.001 s gives a deadline
      of 17 s; each of the five image-error reasons ends the wait; the deadline fixture uses the literal
      reason, not the constant under test; a window that passed with the interrupt set, so the delete
      did not wait, gives `check-pod-interrupted`, marked;
   3. a create that printed no JSON object or nothing, and a pod read that printed no JSON object:
      `output-unparseable`, after a delete, the create's marked;
   4. creates the scripted runners leave unanswered, here and in `checks_test`, now print a pod, as
      `-o json` does. The scripted cases run on #2829's fake clock; only the first interrupt case uses
      the system clock, since it checks that an interrupt ends a real pause.

   `cluster_test` reads a JSON object, nil for a failed call, and `output-unparseable` for other text,
   empty output, `null`, a number, a string and a list; `access_test`, `enforcement_test` and
   `readiness_port_test` each give their caller output that is not JSON and get the anomaly.

   The script is shell. `checks_test` compares the probe's argv with `http-script` itself, so it would
   pass for any script; the script's behaviour is tested on the kind cluster (items 3 to 5).
2. Unit mutants, each reverted byte-identical, 18 of 18 killed. On the first version of the fix: the
   lost create's anomaly left unmarked, and its pod not deleted. On this head: an unconfirmed create
   given as a refusal, not deleted, left unmarked, or marked only when its delete answered; a timed-out
   answer whose delete did not wait given as it is; the deadline rounded down; `ErrImagePull` dropped
   from the image errors; the deadline reason misspelled. For output with no JSON object: `parsed`
   throwing again, accepting JSON that is not an object, or reading empty output as nil; a pod read's
   anomaly not ended on; a create's read as applied; and the anomaly dropped by `managed-namespaces`,
   `enforcement/failure` and `observe-state`.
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
4. The next PR's `http_checks_test`, stacked on this one, through the provider against this script on
   the Kubernetes 1.37 kind cluster: 6 tests, 39 assertions, no failures. A status line with no line
   end, then a held connection, reads as timed out at a 3 s timeout; a bare CRLF, then a held
   connection, reads as not connected in under 10 s with a 20 s timeout; `host` answers `HTTP/1.0 204`
   with no reason phrase, which needs the CR cut. The whole kind suite on 1.37 and 1.30 is recorded in
   that PR.
5. Script mutants through those cases on the kind cluster, each reverted byte-identical, 5 of 5 killed:
   a line with no line end checked as a status; an empty line read as timed out from its emptiness
   rather than the watchdog's file; a watchdog that makes no file; no `.` after `head`'s output; the
   CR not cut. Dropping the script's kill of `nc` after `head`, or swapping it with the watchdog's,
   changes nothing a test can see: the script no longer waits for `nc`, and `sh` runs as the
   container's first process, so `nc` ends when it exits. The kill stays so the script does not lean
   on that.

## Deployment Plan

Nothing deploys.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Fixes three Copilot threads on #2829: the lost create
(4892763829), the unterminated status line (4892763909), and the timeout read from `nc`'s exit
(4892763944), and the `check-pod-unconfirmed` wording thread here (4893708447). Builds on PRs #2827
and #2829. Next: the cluster tests for HTTP checks, stacked on this PR.

## Checklist

- [x] A lost create reported as may still run
- [x] A status only from a line ended by LF or CRLF
- [x] Timed out only when the watchdog fired
- [x] Output with no JSON object an anomaly, a create answered that way uncertain
- [ ] Cluster cases run against this head
- [ ] CI green, Copilot threads resolved, squash-merged
