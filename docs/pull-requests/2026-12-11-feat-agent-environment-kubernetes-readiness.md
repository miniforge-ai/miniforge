<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): observe a namespace and run command and TCP checks

## Overview

For issue #2511, PR 3a of the readiness work: the Kubernetes provider implements the readiness port
from #2775. `observe-state` reads the environment's namespace in one kubectl list and returns the
observed state that #2752 classifies. `run-check!` runs command and TCP checks in the workload
container, and the pod itself stops each check at its timeout. HTTP checks (3b) and image checks (3c)
return `check-unsupported` until those PRs land. The readiness model gains one optional field so that
the observer can report a wrong-architecture image from what the cluster shows.

API surface class 1: in-process EDN. Cluster access: list and get reads in each environment
namespace.

MINIFORGE_PR_BUDGET_OVERRIDE: the diff passes 600 lines with the fixes for seven rounds of review
findings (six, six, four, one, one, two and three) and a follow-up that limits evidence to current pods.
They change the same observation and check code this PR adds and cannot land apart from it.

## Layer

Adapter: `agent-environment-kubernetes`, with small interface additions in `agent-environment`
(`port-anomaly`) and `agent-environment-readiness` (`ClusterDomain`, the optional
`:pod/architecture-errors` and `:workload/causes`, and an escaped check result). All are opt-in, in the
`agent-environments` project. Base branch: `main`.

## Motivation

PR #2775 added the port and its conformance suite, and only the fake passed it. The judge cannot run
against a real cluster until a provider reads the namespace's workloads, Services, Jobs and refusals and
runs the declared checks. The split agreed on #2511 puts the observer and the command and TCP checks
here. HTTP and image checks come in the next two PRs.

TCP checks are in 3a, not 3b as first planned. The suite's `judged` check pairs a command check with a
TCP check on an absent Service and expects `check-failed`. A provider that refused TCP would end the
judge's snapshot with an anomaly and fail the suite.

## Changes in Detail

1. `agent-environment-readiness`:
   1. `Pod` gains an optional `:pod/architecture-errors`. A provider that cannot learn which
      architectures an image was built for reports each container that showed `exec format error`.
      An entry is a closed map: the container's name, an RFC 1123 label checked by the existing
      `NamespaceName` schema, and where the error was found, `:source/message` or `:source/log-tail`.
      The text is never kept;
   2. the classifier counts such entries as `image-architecture-mismatch`, beside the existing path
      through digests and architectures. Each cause reads `pod/container source`;
   3. `Job` gains an optional `:job/pods`. The classifier reads a Job's pods for the same architecture
      evidence, in a step named `architecture/job.<name>`; whether the Job succeeded is still read from
      the Job alone. A provider gives a Job that succeeded no pods;
   4. the `Workload` and `Job` docstrings state which pods a provider gives: those that decide the
      verdict now;
   5. the interface exports `ClusterDomain`;
   6. `CheckResult` gains `{:result/timed-out? false :result/escaped? true}`, for a process a check
      started that outlived it. The classifier reads it as a failed check, never as a timeout;
   7. `Workload` gains an optional `:workload/causes`: what the provider saw on the workload itself
      that keeps its pods from counting. The classifier lists them first among an unready workload's
      causes.
2. `agent-environment` interface: `port-anomaly`. A provider uses it to return `observe-timeout`,
   `observe-interrupted` and `check-interrupted` with the same type and wording as the controller's own.
   The `run-check!` docstring names the escaped result.
3. `agent-environment-kubernetes` settings, both required, defaults in `provider.edn`:
   1. `:kubernetes/cluster-domain`, default `cluster.local`. The API does not report it;
   2. `:kubernetes/check-grace-ms`, default 10000. A check's call may run this long past the check's
      own timeout, to cover the identity read, the start of the exec and reading its answer.
4. `provider-rbac.yaml`: the pod access ClusterRole that the provider binds in each namespace it creates
   gains list on Deployments, StatefulSets, DaemonSets, ReplicaSets, Jobs, Services, EndpointSlices
   and events, and get on Services. All are reads. Node list was already granted.
5. `manifests`: the workload and service containers set
   `terminationMessagePolicy: FallbackToLogsOnError`. With runc, an exec format error goes to the
   container's log and not to its status. Under this policy the kubelet copies the log's tail into the
   terminated state's message, which the observer reads.
6. `observation` (new, pure): one List of the namespace's objects and the nodes' architectures become
   an `ObservedState`. `objects` (new, pure) holds the helpers it reads objects with: by kind,
   controller, deletion, condition, label and annotation. A pod or ReplicaSet belongs to the object its
   owner reference marked `controller: true` names; other owner references only tie deletion.
   1. Deployments, StatefulSets and DaemonSets, each with its current pods: the controlled pods whose
      revision is the controller's current one and that are not being deleted. For a Deployment, the
      current pods are those of the ReplicaSet whose `deployment.kubernetes.io/revision` annotation
      matches the Deployment's. For a StatefulSet, the pod's `controller-revision-hash` label matches
      `status.updateRevision`. For a DaemonSet, the pod's `pod-template-generation` label matches the
      `deprecated.daemonset.template.generation` annotation. An unknown revision matches no pod, and a
      DaemonSet without the annotation gives the cause `daemonset/revision-unknown`. Ready
      counts the current pods whose Ready condition is true. Until `status.observedGeneration`
      reaches `metadata.generation`, ready is 0 and at least one pod is wanted, for every kind, so a
      new DaemonSet whose status counts are all still 0 is not satisfied. Once seen, a workload
      scaled to 0 is satisfied at 0 of 0;
   2. only the current pods carry evidence: an old revision's pod or one being deleted adds no
      reasons and no architecture errors. Waiting and terminated reasons come from every container's
      current and last state, init containers included. A container whose status message holds
      `exec format error` is named as an architecture error. A container's last state is read for it
      only while the container waits or has exited non-zero: one running again, or an init container
      that has since exited 0, keeps the old message there. `:pod/images` stays empty;
   3. each pod with no controller owner reference, the provider's own pod among them (its Namespace
      owns it but does not control it), as a workload of kind `pod` with one desired pod. It is ready
      when its Ready condition is true and it is not being deleted, or when it has succeeded. A pod
      being deleted carries no evidence. A pod a controller owns counts only under that controller;
   4. Services with their ports, and the addresses of ready endpoints from EndpointSlices. An endpoint
      with no ready condition counts as ready, as kube-proxy treats it. ExternalName Services and
      Services with no ports are left out;
   5. Jobs, from their `Complete` and `Failed` conditions. A running or failed Job carries the pods it
      controls, whose evidence explains the failure; a Job that succeeded carries none, so an error on
      an attempt before its success fails nothing;
   6. refusals: the messages of `FailedCreate` events, once each. An event counts only while the
      ReplicaSet, StatefulSet, DaemonSet or Job it names is in the same read and still short of pods.
      An event lasts an hour, and a controller that has since been fixed or deleted has no current
      refusal. A Job is short while it is unfinished and its active pods are fewer than
      `min(parallelism, completions - succeeded)`, or than its parallelism when it sets no completions
      and no pod has succeeded. A work-queue Job, with no completions, makes no new pods once one has
      succeeded and only waits for its active ones, as the job controller's `manageJob` sets
      `wantActive`; it is never short then. Succeeded pods include those under
      `uncountedTerminatedPods.succeeded`, which the controller counts before it moves them into
      `succeeded`. A suspended Job wants no pods and is never short. A DaemonSet is short while
      `updatedNumberScheduled` is below `desiredNumberScheduled`; a ReplicaSet or StatefulSet while
      `status.replicas` is below `spec.replicas`.
7. `checks` (new): a check runs through kubectl exec in the workload container under `bounded-script`.
   The script starts the check with `setsid`, so the check leads one process group with every process
   it starts. A watchdog kills that group at the check's timeout. When the check exits first, the
   script kills the group before cancelling the watchdog, so no process the check left behind holds
   the output streams open. Before it runs anything, the script checks for `setsid`, `tr`, `grep`,
   `cat`, `sleep` and a readable /proc; without one it writes `miniforge-check-unsupported` and exits
   126, which `result` maps to `check-unsupported`. The watchdog counts the bound down in `sleep 1`
   steps, then sleeps the fraction, each sleep started in the background and waited for. A cancel
   interrupts the wait, and the watchdog's TERM trap kills and reaps its current sleep before it exits,
   so a cancel stops it at once and leaves no sleep behind for the keep-alive, which does not reap.
   Once the countdown ends it ignores cancelling before it kills the group, so a cancel that
   arrives as it kills the group cannot hide the timeout. Only when the watchdog has
   killed the group does the script write a marker to stderr, on a line of its own, and exit 124, so
   `:result/timed-out?` means the check was stopped. The shell's notices go to /dev/null and the
   watchdog holds no output stream, so kubectl exec returns as soon as the check ends. A check that
   has not yet made its session has no group to kill, so the watchdog then kills the launcher's pid,
   and the timeout is still reported. The check runs with `MINIFORGE_CHECK` set to a token, the
   shell's pid and a fresh UUID, which every process it starts inherits unless it clears its
   environment. After each group kill, in the watchdog and after `wait`, a sweep kills every process
   whose environment holds the exact token line, never 0, 1 or the shell itself, so a descendant that
   left the session is found too. If a tagged process still runs a second later, the script writes
   `miniforge-check-escaped` and exits 125, which `result` maps to `:result/escaped?`, never timed out.
   1. A command check returns its exit code.
   2. A TCP check reads its Service's type and cluster IP from the API and runs `nc -z -n` against
      the IP. A missing Service has not connected, and nothing runs. A headless or ExternalName
      Service is `check-unsupported`: both would need a name resolved in the container.
8. `provider`: the record implements `ReadinessProvider`:
   1. `observe-state` checks the target's cluster and namespace UID, then makes the list and the node
      read, all on one deadline of `timeout-ms`. Any answer once that deadline has passed is
      `observe-timeout`, a state built late as well as a failed read. An interrupt is
      `observe-interrupted`, and the flag stays set;
   2. `run-check!` checks the UID and the current profile, as `exec!` does, then runs the check. An
      interrupt is `check-interrupted`, marked as an unseen end, and the flag stays set. A boundary
      failure after the exec started is marked by `cluster/marked-if-unseen`, as for `exec!`;
   3. `guarded`, shared by every call on an existing environment, now takes its runner from the
      caller. It refuses a target whose namespace is not a string before any kubectl call.
9. The kind cluster test runs `run-readiness-conformance` against the provider. `:checks-run` counts
   the provider's kubectl execs by namespace through a runner the test wraps; the provider itself
   keeps no log of its execs. A second kind test runs, with a 1 s bound and a 5 s grace, a check that
   exits and leaves `sleep 10` running, and a check that writes stderr with no closing newline and
   then outlives its bound. It then runs 50 checks that exit at once under a 29.517 s bound, back to
   back, so cancels land at every point of the watchdog's start, and 2 s after the last reads `ps` in
   the container: no `sleep` and no process holding that bound is left, and the container holds as many
   zombies as before the 50. A check whose PATH lacks `tr` exits 126 with the unsupported marker.

## Design Notes

The verdict is advisory to the agent and is not evidence for any gate. Command and TCP checks run in the
workload container, where the agent's own processes run, so an agent that interferes with a check
misleads only itself. Nothing that gates, merges or receipts work reads the judge's verdict: no
component outside `agent-environment` calls `judge!` or reads `:environment/judge` receipts.
`agent-worker` reads acquire readiness (`readiness`), which this PR does not change.

The container's root filesystem is read-only and the agent has no NET_ADMIN, so it cannot replace the
busybox tools or reroute traffic sent to a cluster IP. It can write `/etc/hosts`. That is why a TCP
check connects to the IP the API gives and never resolves a name in the container.

Architecture. The Kubernetes API does not say which architectures an image was built for, and the
model from #2752 needed a digest and a non-empty set of architectures. The model now also accepts a container
that showed the error, so the observer can report a wrong-architecture image from the cluster alone.
The digest path stays for when registry metadata is available. Tested on a kind cluster (runc 1.4.3):
an entrypoint that fails with exec format error leaves the terminated state with reason `Error`,
exit code 255 and no message. The text goes only to the container's log. Under
`FallbackToLogsOnError` the message carries it. Limits:

1. The workload can fake or hide the marker. This is acceptable because the verdict is advisory.
2. A node with qemu binfmt emulation runs a wrong-architecture image emulated, so no error appears and
   no mismatch is reported. The kind node used for these tests registers qemu for x86_64.
3. Only the status message is read. Containers the provider did not build show the error only if
   their manifests set `FallbackToLogsOnError`. A bounded log-tail reader for those containers, behind
   `get` on `pods/log`, is the approved next change. A cluster without that grant will then still
   fall back to the message path only.

Evidence never carries message or log text. Under `FallbackToLogsOnError` a termination message is
the tail of the container's log, which is workload output and can hold secrets. The observer records
only the container's name and the source. The text goes into no verdict, event, span or anomaly.

`FallbackToLogsOnError` also copies up to 2048 bytes or 80 lines of a failed container's log into the
pod's status, which anyone who can get pods in the namespace can read. The workload container's log
holds only the output of its keep-alive entrypoint; agent commands run through exec, whose output
never reaches that log. A service container's log is the service's own output.

Readiness during a rollout. Ready is counted from the pods, not from the controller's status counts.
A DaemonSet's counts are of nodes: with `maxSurge: 1` one node can hold a ready old pod and an unready
new one while every count is 1. The DaemonSet rule compares the template generation annotation, not
`metadata.generation`. On the kind cluster a spec change outside the template raised the generation to
2 while the annotation and the pod's label stayed 1; the DaemonSet controller compares the same two.
The read already lists every object these rules read, so the RBAC is unchanged; no ControllerRevision
is read. A StatefulSet held at a partition never brings every pod to the update revision, so it never
reads ready. A pod controlled by a kind the read does not list as a workload, such as a ReplicaSet with
no Deployment or a custom resource, counts nowhere.

The DaemonSet annotation is the API server's, not a client's, and the source is the same at v1.30.14 and
at current master. The registry strategy (`pkg/registry/apps/daemonset/strategy.go`) sets the internal
`spec.templateGeneration` to 1 on create and raises it when the template changes; the apps/v1
conversion (`pkg/apis/apps/v1/conversion.go`) writes it into the annotation on every read. The
DaemonSet controller reads the annotation (`GetTemplateGeneration`) and labels each pod it makes with
`pod-template-generation` (`CreatePodTemplate`), and `IsPodUpdated` compares the two, in
`pkg/controller/daemon/util/daemonset_util.go`. On the kind cluster (1.37) a JSON patch that removed
the annotation left it in place on the next read. If it were ever absent, no pod could be shown
current and the DaemonSet would never be ready; its cause `daemonset/revision-unknown` says why.

A refusal during a rollout. A DaemonSet counts a node running only an old pod as scheduled, so with
`maxSurge: 1` on one node an old ready pod keeps `currentNumberScheduled` equal to the desired count
while admission refuses every new pod. The shortfall therefore uses `updatedNumberScheduled`. A
ReplicaSet cannot be masked this way: each holds one revision's pods, so the new ReplicaSet's own
`status.replicas` stays below its `spec.replicas`. Nor can a StatefulSet: it deletes a pod before it
creates the replacement under the same name, so a refused replacement lowers `status.replicas`. On the
kind cluster, with an admission policy refusing the new template in a scratch namespace, all three
behaved so: the DaemonSet read desired 1, current 1, updated absent (0); the StatefulSet read replicas
0 of 1; the new ReplicaSet read 0 of 1 while the old one held its pod. Each had current `FailedCreate`
events. A limit remains: an event counts again whenever its controller is short within the event's
hour, so during a later rollout a refusal since fixed reads as current until the rollout ends. The
judge retries that verdict like any other that is not ready.

Evidence from current pods only. A stale error on a pod that no longer decides readiness must not fail
a run that has recovered: during a rollout that fixes an image, the old ReplicaSet's pod can still
crash-loop on `exec format error` while the new pod is ready. So a workload's pods are the same current,
live pods its ready count uses, and a succeeded Job has none. The classifier does not stop early: it
evaluates every step and picks the reason first in precedence, and the judge retries every verdict
that is not ready, unless the command failed. The only reason a pod can decide is
`image-architecture-mismatch`, through the architecture step, and that step now sees current pods only.
A workload's unreadiness comes from its counts; its causes list the current pods' reasons.

Timeouts. A read of the namespace ends within its budget because `runner-for` puts every call on one
operation deadline. A check's budget is its own, and the call around it may take
`:kubernetes/check-grace-ms` longer. A client deadline cut short would leave the check running in the
pod with its end unseen. If the call still outlives its deadline, its anomaly is marked as an unseen
end, and the script still stops the check in the pod at its timeout.

The watchdog's cancel. The script cancels the watchdog only after the check's leader has died. The
watchdog must stop at once and leave nothing: the keep-alive does not reap, so a process whose parent
has gone stays a zombie and holds a pid until the pod ends, and readiness runs checks for the
environment's whole life. The first design slept in one background child and killed it from a TERM
trap set after starting it, so a cancel between the two leaked the whole sleep. The fourth round's
countdown had no trap and slept in the foreground. Busybox runs that `sleep` inside the shell, but
where `sleep` is a program, as on Debian, each cancel orphaned the current sleep: 20 fast checks left
20 zombies. Now the trap is set once, before any sleep. Each step runs `sleep 1 & z=$!; wait "$z";
z=`, and the trap runs `[ -n "$z" ] && kill "$z" && wait "$z"; exit 143`. A trapped TERM interrupts
`wait` at once, so a cancel is still immediate, and the watchdog reaps its sleep before it exits. Two
windows remain. A cancel between starting a sleep and noting its pid leaves that sleep, which ends
within a second and becomes one zombie. A cancel after `wait` reaped the sleep but before `z` is
cleared signals the freed pid; the kernel hands out pids in order, so that pid is reused only after
every other one in the namespace. A cancel that lands after the countdown but before `trap '' TERM`
comes only after the check exited by itself, so reporting the check's own status is right. After a
timeout the leader dies from the watchdog's own group kill, so a cancel can reach the watchdog between
its group kill and its exit; ignoring TERM from the end of the countdown keeps that cancel from turning
a timeout into exit 143. No test forces this window; in the fourth round the cluster mutant that drops
`trap '' TERM` survived. Counting down adds the loop's own time to the bound; the call's grace covers
it.

Processes that leave the session. A descendant that calls `setsid` leaves the check's process group,
so the group kill misses it. If it closed its streams the check read as timed out while it ran on; if
not, the exec hung until the outer bound. The token in the environment follows it into its new
session and through a double fork. Two limits remain, stated in the namespace and `bounded-script`
docstrings: a process that both leaves the session and clears its environment is not found, and the
kind test asserts that; and a pid can be reused between reading it and killing it, as in cancel. The
token starts with the shell's pid, so no two running checks share one even if the UUID read fails.

Workload images. A check needs a POSIX `sh`, `setsid`, `tr`, `grep`, `cat`, `sleep` and a readable /proc
in the workload image, and an `nc` with `-z` for a TCP check; `kill` is a shell builtin. The pinned
busybox has all of them, and so does Debian 13 except `nc`. Cancel already needs `sh`, `sleep` and
`kill`. Without them:

1. no `sh`: the exec cannot start. kubectl exits 1 with no `command terminated` line, so `run-check!`
   returns `exec-status-unknown`, marked as an unseen end, and the judge's call ends with that anomaly;
2. no `setsid`, `tr`, `grep`, `cat` or `sleep`, or no readable /proc: the script runs nothing, writes
   `miniforge-check-unsupported` and exits 126, and `run-check!` returns `check-unsupported`, which
   also ends the call. Before this check, a missing `setsid` gave exit 127, a failed check unless the
   check expected 127; a missing `tr` or `grep` turned the sweep off, so a check whose child left the
   session was reported timed out while the child ran on for 30 s; a missing `cat` turned off the
   escape check;
3. no `nc`: a TCP check exits 127 and has not connected.

## Known Limits

1. The keep-alive, `tail -f /dev/null` as PID 1, does not reap. Any process orphaned in the workload
   container stays a zombie until the pod ends and holds a pid against the pod's limit. That includes
   a check's descendants killed by the group kill or the sweep after their parent has gone, and an
   agent command's orphans. The watchdog reaps its own sleeps, so a check that leaves nothing behind
   adds no zombie, on busybox or on Debian.
2. A process that both leaves the check's session and clears its environment is not found.
3. A pid can be reused between reading it and killing it: in the sweep, in cancel, and in the
   watchdog's trap when a cancel lands after `wait` reaped a sleep and before its pid is cleared.
4. A cancel between starting a watchdog sleep and noting its pid leaves that sleep, which ends within a
   second and becomes one zombie.
5. Without `sh` in the workload image a check ends the judge's call as `exec-status-unknown`, not as a
   verdict.

## Testing Plan

1. Unit tests (`clojure -M:dev:test`) for both components: 128 tests, 710 assertions, no failures; with
   `agent-environment`'s judge, fake readiness and readiness conformance tests, 170 tests and 905.
   1. `observation_test`: a namespace list with a Deployment mid-rollout whose old ReplicaSet's pod is
      still ready, a pod that cannot start, one killed for memory, a StatefulSet behind its spec and
      left to the default replicas, a StatefulSet with a ready pod at an old revision, a DaemonSet whose
      spec generation is past its template generation with a ready old pod and an unready new one on one
      node, a Deployment whose Ready pod is being deleted beside an unready replacement, a Deployment
      whose new pod is ready while its old pod crash-loops on `exec format error`, a DaemonSet whose
      first status is all zeros, a one-node DaemonSet whose new pod admission refused while its old pod
      stays ready, an init container that exited 0 after the error, pods no controller owns (one being
      deleted, one whose container exited 1 after the error, one with a non-controller reference to a
      StatefulSet), a ready sidecar whose last state holds `exec format error`, nine Jobs (a failed one,
      a running one and one that succeeded on a retry each have a pod showing that error), Services of
      every shape, and current and stale refusals. The stale ones include a Job running its one pod, a
      Job running a pod for each completion left, a suspended Job, and two work-queue Jobs with one of
      two pods active after one succeeded, its success counted in one and not yet counted in the other.
      The result validates as an `ObservedState`. The architecture error names the container and source;
      the secret printed in the fixture's message appears nowhere in the state or the verdict; and the
      error alone decides `image-architecture-mismatch`. A failed service container in the provider's
      own pod gives `dependency-unready` while the command check passes. A running or failed Job's pod
      with the error gives `image-architecture-mismatch`; a Job that succeeded on a retry, and the
      Deployment whose old pod still shows the error, are ready. Each workload lists only its current,
      live pods. The unseen DaemonSet with a passing command check is `dependency-unready`; the surging
      DaemonSet's refusal is kept and gives `policy-refused`; a work-queue Job with one of two pods
      active and none succeeded keeps its refusal and gives `policy-refused`, and the same Job after a
      success, in `succeeded` or only in `uncountedTerminatedPods`, gives `dependency-unready`. A
      DaemonSet without its template generation annotation is never ready and gives the cause
      `daemonset/revision-unknown`; no workload whose revision can be read has a cause;
   2. `checks_test`: the exact exec argv; exit codes; a timeout only with the marker; an escaped
      result only with its marker, for command and TCP checks; `check-unsupported` only with its marker,
      for command and TCP checks, never marked as still running; TCP to the cluster IP with the `nc`
      wait rounded up; a missing, headless or ExternalName Service; HTTP; an unseen end marked; and a
      Service read failure left unmarked;
   3. `readiness_port_test`: the read and the node architectures through the provider; the timeout
      only after the budget, for a failed read and for a state built after it; interrupts on both
      calls; malformed targets refused before any read; and
      a check refused under a changed profile while a read is not;
   4. `settings_test`: both settings are required and checked. `manifests_test`: every container
      the provider builds sets `FallbackToLogsOnError`;
   5. `classifier_test`: an architecture error alone is a mismatch, an empty set is not, and an entry
      with text under any key, a free-text container or an unknown source is invalid evidence. A Job
      pod's error is a mismatch named `architecture/job.<name>`, and a Job pod's entry with text is
      invalid as well. A container named `1db` with the error is a mismatch, not invalid evidence. An
      escaped result is a failed check; `evidence_test` accepts it only with `:result/timed-out? false`.
      A workload's own causes come first among its step's causes; `evidence_test` accepts them as
      non-blank strings.
2. Cluster, on a kind cluster on Podman (arm64, Kubernetes 1.37): `bb test:kind` ran 25 tests with 180
   assertions and no failures in 964 s at e252e500d, including `run-readiness-conformance` against the
   provider and both check tests. By hand on the same cluster, with scratch namespaces and the admission
   policy deleted afterwards:
   1. the exec format error status shape above, with and without `FallbackToLogsOnError`;
   2. the Service read gives `ClusterIP/<ip>`, `ClusterIP/None` for a headless Service,
      `ExternalName/` for an ExternalName Service, and nothing for an absent one;
   3. `bounded-script` running `nc -z -n` in a busybox pod: an open ClusterIP port exits 0 in 0.1 s,
      a port the Service lacks exits 1, and an address that drops packets, under a 1.5 s bound, exits
      124 with the marker in 1.6 s;
   4. as the provider's account, in a scratch namespace bound to its pod role, the namespace list, the
      Service read and the node read succeed, and the list calls the core `events` API. A Service read
      in a namespace without the binding is forbidden;
   5. revision labels: a StatefulSet's pod carries `controller-revision-hash` equal to
      `status.updateRevision` once updated, and the old value until then; a Deployment's new
      ReplicaSet carries the next `deployment.kubernetes.io/revision`, as the Deployment does; a
      DaemonSet's generation rose to 2 on a `minReadySeconds` change while its template generation
      annotation and its pod's `pod-template-generation` stayed 1, and both moved to 2 when the
      template changed, and a JSON patch that removed the annotation left it in place on the next read.
      Version 1.30 was checked in the Kubernetes source, not on a cluster (see design notes);
   6. the watchdog in a busybox pod whose keep-alive is `tail -f /dev/null`, as the provider's is.
      Busybox runs a foreground `sleep` inside the shell that calls it, so a single long sleep in the
      watchdog never outlived a cancel there; a backgrounded `sleep` runs in a forked shell whose
      command line is the script's, and outlives a cancel unless something kills it. With the
      countdown, 50 fast checks left no process at all, even at once; a check past a 1 s, 2.5 s or
      0.3 s bound exits 124 with the marker, a check exiting 3 exits 3, and a check that leaves a
      child behind returns at once. The second-round script, run 50 times the same way, did not show
      the race Copilot described; it was found by reading;
   7. the rollout refusals described under design notes, with a validating admission policy bound to
      a scratch namespace that refused the new template;
   8. the sixth round's script in a busybox pod. With a `setsid` first on PATH that sleeps 3 s, the
      script before the fallback ran 13 s and exited 0; the fixed one timed out in 1.0 s and left
      nothing. A child that leaves the session under a 1 s bound timed out in 1.0 s and was gone; the
      script before the sweep left it running. A double fork left nothing; before the sweep it leaked
      in 1 of 5 runs, as the group kill sometimes lands before the grandchild leaves. A child that
      also clears the tag ran on. 50 fast checks left nothing. With `kill` replaced by a recorder the
      script exited 125 with the escaped marker in 2.1 s. Busybox `env -u`, `tr` on NUL and a
      function named `kill` behave as the script and the tests assume;
   9. the seventh round's script in a Debian 13 pod (`rust:1-slim`, dash, already local in Podman and
      loaded into the kind node; nothing was pulled) and a busybox pod, both with the provider's
      security context. Item 8's cases, run with the current script, behave on Debian as on busybox.
      With the fourth-round countdown, 20 fast checks left 20 zombie `sleep`s on Debian; with the trap,
      50 fast checks under a 5 s bound and 20 under 0.5 s left no new zombie on either image. On Debian
      fast checks took 129 to 157 ms each inside the pod with either script. With each of `setsid`, `tr`,
      `grep`, `cat` and `sleep` left off PATH, the script exits 126 with the unsupported marker on both
      images, except `sleep` on busybox, a shell builtin there that is never missing. Before the
      preflight, a missing `tr` or `grep` let a session-leaving check report a timeout after 30 s with its
      child still running. With no `sh`, kubectl exits 1 with no `command terminated` line.
3. Mutants: 99 runs over seven rounds, each reverted byte-identical (the driver compares the tree before
   and after). On the final code every mutant is killed:
   1. `observation`: the ready count (the old-pod subtraction, the DaemonSet and Deployment totals, the
      generation check, the default of 1 replica); pods found through ReplicaSets; endpoints with no
      ready condition; ExternalName and portless Services; the FailedCreate filter and its dedup; last
      and init container states; the marker match and its source; Job outcomes; DaemonSet and Job
      shortfall;
   2. `checks`: the timeout marker; connected from the exit code; a missing, headless or ExternalName
      Service; the type split; decimal seconds; the rounded `nc` wait; marking an unseen exec and not
      marking a failed Service read; the bound on command checks; HTTP refused;
   3. `provider`: interrupts on both calls; `observe-timeout` only after the deadline;
      `check-interrupted` marked; the string namespace check; the profile check on checks; a failed
      list; the node read;
   4. readiness model: architecture errors ignored; the closed map; the container as an RFC 1123 label; the
      source enum; the cause naming the container and source;
   5. `manifests`: the termination message policy on workload and service containers, and its value.

   The review fixes added a seventh round of 29 unit mutants and 2 cluster mutants, all killed:
   the revision match for each kind, the template generation against `metadata.generation`, the Ready
   condition, the seen-generation rule, an unknown revision, the controller check, pods no controller
   owns, a succeeded pod, the Job shortfall (`min`, completions left, active pods, finished Jobs,
   default parallelism, suspension), each controller's shortfall, a late state, and in `bounded-script`,
   run on the cluster, the group kill after the check exits and the newline before the marker.

   The second review round added 13 unit mutants and 3 cluster mutants. All 13 unit mutants are
   killed: the running guard on the last state, both ways; the deletion guard in the ready-pod rule,
   in the controller count, in the standalone count and in `deleting?`; the `controller: true` term;
   a Job's pods dropped or found under no owner; the Job architecture step dropped or misnamed; the
   Job pods key made required; and its pods made `:any`, which survived until the test above that a
   Job pod's entry with text is invalid. Two cluster mutants are killed: a cancel that leaves the
   sleep running, and a cancel that exits 0. The third, dropping `trap '' TERM`, survives, as the
   design notes explain. The fourth round replaced that watchdog with the countdown; its cluster
   mutants are below.

   The follow-up on current-pod evidence added 7 unit mutants, all killed: a Deployment's old
   ReplicaSets' pods, a StatefulSet's or DaemonSet's old-revision pods, and terminating pods let back
   into a workload's pods; a deleting standalone pod's evidence kept; a succeeded Job's pods kept; a
   failed Job's pods dropped; and the ready count taken from every current pod.

   The third review round added 6 unit mutants, all killed: no minimum of 1 for an unseen workload;
   the DaemonSet shortfall back on `currentNumberScheduled`; the last state read unless running, read
   without the waiting case, and read without the non-zero case (which survived until the fixture
   gained a pod whose container exited 1 after the error); and the container name back on `DnsLabel`.

   The fourth round's countdown has 3 cluster mutants, run against the 50-check test on the kind
   cluster. A backgrounded long sleep with no trap is killed: its sleep is still alive 2 s after the
   last check. A single long foreground sleep survives, because busybox runs it inside the watchdog's
   shell, so the cancel kills it too; with a `sleep` binary it would leak. Dropping `trap '' TERM`
   survives, as before.

   The fifth round added 3 unit mutants, all killed: a work-queue Job short of its parallelism after
   a success, a work-queue Job never short, and succeeded pods counted without the uncounted list.

   The sixth round added 4 cluster mutants and 5 unit mutants, all killed. Without the launcher-pid
   fallback, the late-session check ran 13.2 s and exited 0. The escape test first runs the script
   with `kill` replaced by a recorder, and runs no check with real signals unless that dry run
   passes. It killed a sweep that does nothing (no tagged process named), a sweep that also signals
   PID 1 (the recorder saw `1`, and nothing was sent), and a script without the wait for tagged
   processes (exit 124, not 125). Unit mutants: the escaped mapping dropped, read as a timeout, or
   taken without its marker; the escaped schema dropped, or allowing a timeout beside it.

   The seventh round added 4 unit mutants and 2 cluster mutants, all killed: the DaemonSet cause never
   given; a workload's causes dropped from its step; the unsupported mapping dropped, or taken without
   its marker. On the cluster, without the watchdog's trap the zombie count went from 2 to 52 across the
   50 fast checks, and with `tr` dropped from the preflight the PATH without `tr` exited 127, not 126.
   By hand, without the trap 50 fast checks left 50 zombies on Debian and 50 on busybox, where the
   backgrounded `sleep` is now a child of its own.

   Survivors found on the way, and fixed: the observation test computed its state when loaded, so the
   first round could not reach observation mutants until the driver reloaded it; the StatefulSet
   fixture set its replicas, leaving the default untested; a node-label guard was dead and was removed;
   a message without the marker, a free-text container name and an unknown source were untested.
4. clj-kondo and stratum-lint are clean.

## Deployment Plan

Nothing deploys. On a cluster where the provider's access is already installed, `install-access!` has
to run again to grant the new reads. Until it does, a read is refused and `observe-state` returns that
anomaly.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Builds on #2752 and #2775. Next: the log-tail reader for
architecture errors, HTTP checks (3b), image checks (3c), the policy-gated namespace identity (PR 4),
and the sample repository and cluster tests (PR 5).

Follow-up: a keep-alive that reaps, either a minimal init as the default `:kubernetes/keep-alive` or a
documented requirement on the image's keep-alive. `shareProcessNamespace` is not an option: it would
expose the proxy sidecar's processes to the workload.

## Checklist

- [x] `observe-state`, and `run-check!` for command and TCP checks
- [x] Architecture errors in the readiness model, with no workload text
- [x] Read-only access in each environment namespace
- [x] `run-readiness-conformance` passes on a kind cluster
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
