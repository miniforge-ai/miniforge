<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(N11-delta-2): gateway evidence at release, the server-sent event bound, and Annex A on main

## Overview

Three additions to N11-delta-2 §5.8, the model gateway, which #3315 specified, and a correction of Annex A:

1. §5.8.10: when release cannot read the gateway's request lines whole, it still removes the sidecar and
   records `:evidence/model-gateway-unavailable` with the reason, never an empty `:evidence/model-gateway`.
2. §5.8.7 item 4: an event's size, which the 1 MiB bound limits, is its bytes without line terminators.
3. Annex A now records the code on main, and each PR that changes a recorded behavior updates its bullet. Six
   bullets that code merged since 2026-12-09 had made false are corrected.
4. §5.8.9 and §5.8.10: release removes the capsule, then stops the sidecar with a grace longer than the new
   `:drain-ms` field, and reads its lines only once it has stopped. The gateway drains on the stop signal and
   ends its output with `{:model-gateway/drained true :model-gateway/requests N}`. The lines count as whole only
   when exactly N request lines precede that line; otherwise the evidence is marked missing with `:not-drained`
   or `:count-mismatch`.

## Motivation

1. §5.8.10 said only that release reads the lines and records them. It did not say what release records when
   the read fails. An empty list would read as a run that made no model calls, so the evidence would fail
   open. The runner fails past its capture limit and drops the output, so the lines are either whole or
   missing. #3348 implements the marker.
2. §5.8.7 bounded "the bytes of the current event" without saying whether its line terminators count. An
   implementation that counts the terminators gives an event at the bound a different outcome with CRLF than
   with LF. One that counts the bytes it holds when a read ends can also differ by where the upstream split its
   reads. That outcome can be neither tested nor reproduced. Counting the bytes without line terminators makes
   it one outcome per event. #3329 implements the definition.
3. Annex A said it recorded the code as of `21deea8fe` (2026-12-09), while the gateway PRs update its bullets one
   at a time, so its date no longer held. Several bullets also no longer matched main: #3340 added the
   open-egress warning the annex said no code emits, and #2866, #3133, #3192 and #3253 changed what it says
   about Kubernetes and container labels.
4. Release read the gateway's lines while it was still running. The gateway writes a request's line when its
   relay finishes, so a request in flight at the read lost its line, and release still reported the list as
   whole. Review of #3348 found this. A last line that carries the count closes it: a missing last line shows
   the gateway did not drain, and a wrong count shows a line was lost.

## Changes in Detail

1. §5.8.7 item 4: the definition of an event's size.
2. §5.8.10: the unavailable marker, when it applies (no sidecar holds the ownership id, or the read fails, times
   out or passes the runner's capture limit), and that its reason holds none of the runtime's stderr, which can
   carry the sidecar's own.
3. §9: the evidence key `:evidence/model-gateway-unavailable`.
4. Conformance: N11D2.EG.49 for the marker.
5. Test Obligations 47 (unreadable logs; readable ones give the lines only when whole) and 48 (one outcome per
   event at the bound, whatever the split and the terminator).
6. The date.
7. Annex A:
   1. The header: the annex records the code on main, and a PR that changes a recorded behavior updates its
      bullet in the same PR.
   2. Destination guard: `rg '169\.254|ssrf'` now finds the `agent-environment` egress conformance check and a
      Kubernetes settings test. Neither blocks a destination. The bullet now says that no code refuses a
      destination by address class (§4), and that the Kubernetes NetworkPolicies allow listed destinations only.
   3. Open-egress warning: what #3340 does, for the capsule a run acquires for itself and the one its caller
      acquires, as `mf run --sandbox` does.
   4. Forge credentials: `git-network-command?` is in `oci_cli/git_credentials.clj`, and `exec-in-pod` is in
      `protocols/impl/kubernetes_exec.clj` and reads only `:timeout-ms` from its options.
   5. Registry: §8.1 now names three capabilities, not two. Podman declares `:network-modes/isolated` with its
      create options and qualification facts (#3316); the other two are not declared. `check-isolated` checks it,
      and nothing but its tests calls it.
   6. Naming and release: the launch-attempt label of #3253. The environment record keeps `:container-id` and
      `:container-name`, not the launch-attempt id, and `release-environment!` removes the capsule by name.
      `create-network!` and `remove-network!` exist (#3316), and no acquisition or release calls them.
   7. Model gateway: what main holds and what has no caller yet. #3316's network functions in
      `oci_cli/network.clj`; #3325's `components/model-gateway`, which the miniforge project lists and no brick
      requires; and the gateway image, which `task-runner-images` lists (#3318), so `ensure-all-images!` builds it
      by name when it is missing. No code creates a gateway or a gateway token, or reads the `:gateway` map.
   8. Kubernetes: the dag-executor Job sets `automountServiceAccountToken: false`, and the executor checks that
      the server's Job and Pod still set it and project no service-account token (#3192).
      `agent-environment-kubernetes` creates NetworkPolicies for keyed namespaces (#2866) and for hosted placements
      (#3133), and `projects/job-service` also uses it.
8. Drained evidence:
   1. §5.8.1: the `:drain-ms` field, `5000` for `:claude`.
   2. §5.8.9: the capsule is removed before the sidecar is stopped; the stop's grace is longer than `:drain-ms`,
      and its command timeout is derived from that grace; the stopped sidecar's stdout is read, then it is
      removed.
   3. §5.8.10: the gateway's drain on SIGTERM, in which stopping its server closes the connections of requests
      in flight so their relays end and write their lines; the last line and its count, which counts a line whose
      write failed; the exit without that line when `:drain-ms` passes with a request in flight; and the reasons
      `:not-drained` and `:count-mismatch`.
   4. §5.8.4 item 4: the gateway's config file carries `:drain-ms`, which the executor takes from the
      declaration. The gateway has no value of its own and does not start without a positive one.
   5. Conformance: N11D2.EG.50.
   6. Test Obligations 49 (a request in flight at release keeps its line, and so does one held past `:drain-ms`;
      a killed gateway and a count above or below the lines read give the marker; a line not written within
      `:drain-ms` leaves no drained line) and 50 (the order: capsule removal, sidecar `stop`, `logs`, sidecar
      removal).
   7. Annex A's model gateway bullet: main implements none of the drain yet. No gateway program handles the stop
      signal or writes the drained line, and no release stops a sidecar before reading it or checks that line.

## Testing Plan

Docs only. markdownlint passes. Each claim was checked against the code:

1. The runner past its capture limit: `exited-text-result` in `oci-cli/process` stops the process tree and
   returns the output-limit exit code with no output, as `runtime-runners-stop-a-child-past-the-capture-limit-test`
   checks.
2. `podman logs` writes the container's stderr to its own stderr, so a reason that copied the runtime's stderr
   could carry the sidecar's output.
3. The drain rule, measured on Podman 5.8.3 with `docker.io/miniforge/task-gateway:latest`:
   1. bb 1.13.231 runs as PID 1 under the image's entrypoint, which execs it. `podman stop -t 10` delivers
      SIGTERM, a JVM shutdown hook runs, and its output reaches `podman logs`; the exit code is 143.
   2. http-kit's `server-stop!` with a 3 s `:timeout` returned after 1 ms while an `as-channel` response was
      still pending, and the client got no response. Stopping the server therefore does not wait for a relay,
      so the gateway counts its requests in flight itself.
4. Each Annex A bullet, against main at `8dc63aebcc`:
   1. Profiles: `build-security-args` adds `--network=none` only for `:none` and `:restricted`; `network-profiles`
      is unchanged; `--pids-limit` comes from the registry's `:defaults`. Unchanged.
   2. Governed default: `acquire-execution-environment!` builds an env-config of `:repo-url`, `:branch` and
      `:repo-path` and passes it to `governed-environment/acquire!`; `prepare-sandbox` passes `:repo-url` and
      `:branch`. No workflow or CLI source sets `:network-profile`. Unchanged.
   3. Destination guard: every `169\.254` match is in `agent-environment`'s egress conformance check or a test.
      No match for `ssrf`.
   4. Agent placement: only `runner_preparation.clj` names `:execution/exec-fn`, and no source reads it; the
      `refuse-network-access-when-governed!` docstring still says the agent CLI starts on the host. Unchanged.
   5. Agent credentials: `agent-credential-names`, `filter-env-by-trust`, and `build-launch-plan`'s use of
      `backend-credential-env`, with `:claude`'s two credential names. Unchanged.
   6. Open-egress warning: `open-egress?`, `warn-open-egress!`, `warn-acquired-egress!`,
      `warn-pre-acquired-egress!` and `format-warning-line`, and #3340's doc.
   7. Model gateway: no source creates a gateway or a token, and no source reads a backend's `:gateway`.
      `oci_cli/network.clj` (#3316) defines `create-network!`, `check-isolated` and `remove-network!`, and only
      `network_test.clj` requires it. `components/model-gateway` (#3325) has `interface`, `redact`, `request` and
      `response`; only `projects/miniforge/deps.edn` names it, and no source outside it requires it. #3311
      declares `:claude`'s `:gateway` map, which has no `:drain-ms` yet. #3318 declares the gateway image in
      `images.edn`, which no code runs as a sidecar yet; `task-runner-images` drops only `:default`, and
      `ensure-all-images!` calls `ensure-image!` for each of its keys. This PR adds that main has none of the drain.
   8. Forge credentials: `gh-exec-opts` and its callers, `git-network-command?`, `bootstrap-workspace!`'s clone
      URL, and `exec-in-pod`'s argv, which holds no env.
   9. Proxy variables: `untrusted-env-blanks` and `create-container`'s `-e` for an untrusted plan. Unchanged.
   10. Backend data: `backends.edn` on main declares no credential hosts, and only `:claude`'s `:gateway` map,
       from #3311, declares auth header names and an upstream. Unchanged here.
   11. Registry: `registry.edn`'s capability sets, where only Podman's holds a §8.1 capability,
       `:network-modes/isolated`, with its `:isolated-network-create` and `:isolated-network-qualified` flags; and
       `descriptor/capable?`, used for `:rootless` in `plan_security.clj` and in `check-isolated`.
   12. Naming and release: `container-name-for`, `attempt-label`, `remove-attempt-containers`,
       `release-environment!`, and the environment record `acquire-environment!` returns, whose metadata holds
       `create-container`'s `:container-id` and `:container-name` but no attempt id. `release-environment!` calls
       no network function.
   13. Kubernetes: `kubernetes.clj`'s Job spec, `kubernetes_task_token.clj` and its two callers, and
       `agent-environment-kubernetes`' `room.clj`, `worker_policy.clj`, `worker_guard.clj`, `manifests.clj` and
       the projects whose deps name it. No source in either component creates a proxy pod or a node-isolation
       control.
   14. N11 Annex A.2 still lists network policy enforcement (§8.2) as specified and not implemented.

## Deployment Plan

None. This PR changes only the spec. Its normative sections state what the code must do, and Annex A records
that main implements none of the drain yet. The drain is pending in open PRs:

1. #3348 implements the marker, and #3329 the event bound.
2. #3348's `release!` reads `logs` without `stop` and checks no drained line. #3376, stacked on #3348, adds the
   stop with its grace and the drained-line and count checks. It merges right after #3348, before the first
   caller of `start!` and `release!`.
3. #3330's server at bd23429ff has no stop-signal hook and writes no drained line. Its drain commit, the next
   one on that branch, adds the drain on the stop signal and the drained line with its count.

## Related Issues/PRs

1. #3315, the N11-delta-2 model gateway spec, merged.
2. #3348, the sidecar's start and release, which records the marker. It does not stop the sidecar before
   reading it or check the drained line; #3376 adds both.
3. #3330, the gateway server. At bd23429ff it does not drain on the stop signal or write the drained line; its
   drain commit adds both.
4. #3329, the relay, which bounds server-sent events.
5. #3340, the open-egress warning, merged.
6. #2866, #3133, #3192 and #3253: the Kubernetes and label changes Annex A now records, merged.
7. #3311 and #3318, merged, which updated the model gateway and backend data bullets for their own declarations.
8. #3376, the executor's half of the drain, stacked on #3348.

## Checklist

- [x] Every claim checked against the code
- [x] markdownlint
- [ ] Every Copilot finding fixed or answered
