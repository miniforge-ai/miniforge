<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): end a keyed workload at its lease end

## Overview

A keyed workload now has a kubelet-enforced runtime deadline that needs no
Miniforge controller after the pod starts. The provider sets the workload pod's
`activeDeadlineSeconds` to the whole seconds left in the lease and requests zero
termination grace. The projected token lasts 600 seconds instead of 3600. When
the deadline passes, the kubelet stops the pod with reason `DeadlineExceeded`.
The pod object stays, so the API server keeps accepting the last token issued to
it, but that token
expires at most 600 seconds after issue. The kubelet drops a stopped pod's volumes
from its desired state and does not refresh its token.

## Layer

Kubernetes provider and its installed admission policy, after #2866. Part of #2511;
follow-up item 2 of #2912.

## Motivation

Main has no polling of idle leases (#2858). Without a deadline, an expired lease's
workload keeps running and its token keeps being refreshed until release. A
pod deadline bounds the workload runtime, and a short token bounds how long any
copy of the last credential works after its final issue.

## Changes in Detail

1. `room/deadline-seconds` gives the whole seconds from now to `:environment/expires-at`,
   rounded down. `manifests/pod-manifest` takes `now` and sets the deadline on keyed
   workload pods only. Ordinary pods are unchanged. The provider reads the clock and
   passes it; the manifest and room code read none. A provision reads it twice: once
   to check the lease against the longest lease, and again once the room is set up,
   just before it builds the pod, so the room setup does not lengthen the workload
   past its lease. The later read can only shorten the deadline, so the first check
   still holds. When the lease has ended by the second read, the workload step fails
   and no pod is sent. The provider's clock is a record field, `system-now` unless a
   test sets another.
2. The projection's `expirationSeconds` is 600, the TokenRequest minimum. The
   provider-pods policy now requires exactly 600 instead of at most 3600.
3. A new `:room/max-lease-seconds` in `:kubernetes/room-limits` (default 14400, four
   hours) is the longest lease a keyed room accepts. The provider refuses a longer
   lease with `namespace-key-unavailable`, at the probe and again at provision, before
   creating anything. It compares the lease's remaining milliseconds, before any
   rounding, so a lease half a second past the longest is refused. Settings without
   it are invalid, and `room/supported?` offers no key without it.
4. The policy parameter ConfigMap carries the same value as `room.max-lease-seconds`.
   A new provider-pods rule requires every keyed workload to carry a deadline no
   longer than that value; a missing or malformed entry refuses. Admission cannot
   know a given lease's end, so it checks only that a deadline is set and within the
   longest lease. The provider sets the exact value.
5. The workload requests `terminationGracePeriodSeconds: 0`, also enforced by
   provider admission. Ordinary workloads retain the existing grace-period policy.
   This removes the default 30-second window in which a workload ignoring SIGTERM
   can keep using its key after the deadline. The kubelet still needs to reconcile
   and perform the container shutdown.
6. The merge with main keeps the workload UID from the original create response
   (#3086) and the termination observation path (#3092). The fresh deadline clock
   read now lives in `workload/provision!`, after room bootstrap.
7. The first commit is stratum-lint's autofix of `room.clj` and `room_test.clj`, alone:
   definitions move between layers because they read others in the same layer. No
   behavior changes.

## Testing Plan

1. Unit: `clojure -M:poly test brick:agent-environment-kubernetes` passed:
   133 tests, 808 assertions, 0 failures, 0 errors after the merge with main and
   the zero-grace change.
   1. `manifests_test`: a lease ending 3599.999 seconds away gives 3599, also when
      the end is a `Date`; an ordinary pod has no deadline.
   2. `room_test`: the provisioned keyed pod's deadline lies between the seconds left
      before and after provision; the token lasts 600 seconds. A lease of exactly the
      longest is offered; a longer one is refused by `unavailable?`, by the probe
      with no API call, and by provision with no object. Settings without the
      longest lease are invalid and offer no key. With a clock that moves on between
      the lease check and the pod, the deadline is the seconds left at the later
      read (3000 after 600 seconds; 1 with one second left), and a lease ended by
      then fails the workload step with no pod sent. A lease half a second past the
      longest is refused.
   3. `access_test`: the parameter carries the longest lease. The policy requires
      exactly the projection's token lifetime, reads the entry the parameter writes,
      and requires zero termination grace for keyed pods. `room_test` confirms the
      keyed manifest sets zero grace and the ordinary one leaves the field unset.
2. Prior unit mutants, each run against the tests named in brackets; all 18 were
   killed. Mutants 6, 7, 8, 10 and 11 were run again after the second clock read
   and the unrounded lease comparison, before the merge with main.
   1. Token back to 3600 in `room/projection` [room, access].
   2. Policy token rule back to `<= 3600` [access].
   3. Deadline rounded up instead of down [manifests].
   4. No deadline on the keyed pod [manifests, room].
   5. A deadline on every pod [manifests, room].
   6. Provider deadline computed from a clock 60 seconds stale [room].
   7. Longest lease made exclusive (`<=`) [room].
   8. No lease bound in `unavailable?` [room].
   9. `supported?` without the longest-lease check [room].
   10. Probe judged at a later time, so the lease never exceeds the bound [room].
   11. Provision judged the same way [room].
   12. Parameter without the longest-lease entry [access].
   13. Policy reading another entry name [access].
   14. The pod's deadline taken from the time of the lease check again [room]:
       killed.
   15. No check for a lease ended by the second read [room]: killed.
   16. That check refusing only a negative deadline [room]: killed.
   17. No failed workload step when the lease has ended [room]: killed.
   18. The longest-lease check made on the rounded-down seconds again [room]: killed.
3. Cluster: `room_key_test`, `provider_confinement_test` and `room_policy_test` passed
   on a dedicated kind cluster (Kubernetes v1.37.0): 9 tests, 164 assertions, 0
   failures. They ran on this branch's code merged with main at 2ddbbe8dc. The
   workload image was loaded from a local copy, so nothing was pulled.
   1. The live keyed workload has a deadline within its lease, and its token's
      `exp` less `iat` is 600. The script prints only that difference.
   2. Resending the workload's own shape, and the same with a deadline of exactly
      the longest lease, passes admission and fails only as a duplicate.
   3. Provider admission refuses the shape without a deadline, with one second more
      than the longest lease, and with a 3600-second token.
   4. A keyed workload with a 40-second lease reaches `Failed/DeadlineExceeded`.
4. Once, by hand, on the same cluster: a keyed room with a 1500-second lease ran
   `kubectl auth can-i create deployments.apps` with the key every 30 seconds for
   about 13 minutes. All 27 calls answered yes. The token's `iat` changed once, about
   500 seconds in, and calls kept working after the first token's `exp`. This is the
   case a 600-second token could break. The script printed only elapsed time, the
   answer and `iat`.
5. After the merge with main and zero-grace change, the same three cluster namespaces
   passed again on a disposable Podman-backed kind v1.37.0 cluster: 9 tests, 173
   assertions, 0 failures, 0 errors. The digest-pinned BusyBox image was loaded
   from the cached OCI archive. Linux arm64 kubectl v1.37.0 ran in the room, with
   kubectl v1.35.0 on the host. Admission refused keyed pods with absent or positive
   termination grace. A SIGTERM-resistant PID 1 survived an explicit SIGTERM,
   then exited with code 137 within 15 seconds of the kubelet deadline, measured
   from the container status `finishedAt`. The test cluster was deleted afterward.

## Known Limits

1. The deadline counts from when the kubelet acknowledges the pod, so a workload can
   outlive its lease by the time from pod creation, through scheduling, to that
   acknowledgement. The room setup before creation does not add to it (Changes in
   Detail item 1). While the controller is running, an acquire whose pod is not
   ready before `:kubernetes/ready-timeout-seconds` (default 180) fails and enters
   release. This timeout cannot bound a late start if the controller is lost before
   cleanup. A delayed or unreachable kubelet can also delay actual container exit.
   Zero requested termination grace removes the default grace period, but kubelet
   reconciliation and its minimum shutdown delay still apply.
2. After the deadline the stopped pod object stays until release. Its last token
   works until it expires, at most 600 seconds after issue.
3. Objects the key created, such as Deployments and Jobs, keep running after the
   deadline until release deletes the namespace. Stopping them earlier is #2912's
   revoke-now work.

## Deployment Plan

1. Deploy the provider, then run `install-access!` so the API server has the new
   policy and parameter. In the other order the new policy would refuse the old
   provider's keyed pods, which have no deadline and a 3600-second token.
2. Keyed workloads created before the reinstall keep their one-hour token and run
   without a deadline until release.
3. Set `:room/max-lease-seconds` in `:kubernetes/room-limits` if keyed leases may
   last longer than four hours. Settings that replace `:kubernetes/room-limits`
   must now include it.
