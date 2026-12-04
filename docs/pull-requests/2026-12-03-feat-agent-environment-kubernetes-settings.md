<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): provider settings, manifests and kubectl boundary

## Overview

First of three PRs for issue #2507. It adds the opt-in `agent-environment-kubernetes` component with
the foundations of a Kubernetes environment provider: its settings, the namespace and pod manifests,
and the one place kubectl runs. Cluster reads and the namespace delete follow in the second PR; the
provider itself and a conformance run against a local kind cluster in the third.

API surface class 1: in-process EDN.

## Layer

Foundations and the kubectl boundary. Base branch: `main` (PR #2588, which it was stacked on, is
merged).

## Motivation

Issue #2507 needs a native environment provider for the agent-environment contract. PR #2457 built a
kubectl-based one, but it is stacked on the agent-worker branches and is over the 600-line PR budget.
These three PRs rebuild it on `main`, one stratum each. Re-reviewing the moved code found one defect
in this part: the pinned-image pattern was anchored with `^` and `$`, and Java's `$` also matches
before a trailing newline, so an image reference ending in a newline passed. It is now anchored with
`\A` and `\z`, as the agent-environment contract's patterns are.

Copilot's first review found five more problems, fixed here:

1. Output was captured whole in memory, so a workload printing without end through `kubectl exec`
   could fill the controller's heap before the deadline. Each stream now keeps at most
   `:kubernetes/max-output-bytes` (16 MiB by default) through the `subprocess` component's bounded
   drain; a call past it is stopped and returns `output-limit-exceeded`.
2. An interrupted caller got an unavailable anomaly while kubectl kept running, and the interrupt was
   cleared. The process tree is now stopped and the interrupt set again.
3. A timed-out kubectl got SIGTERM only, with no wait and no SIGKILL, so a wrapper or credential
   plugin ignoring SIGTERM outlived the call. Timeouts, overflows and interrupts now go through
   `subprocess/stop-tree!` (PR #2588): SIGTERM, a grace period, then SIGKILL for every survivor.
4. The deadline bounded only the process's exit, not reading its output afterwards. It now bounds
   both. On JDK 21 under macOS this path does not hang in practice: the JVM closes a process's pipes
   when it exits, even with a child still holding them (EOF 2 ms after exit, against 5 s under bb's
   native image), so the bound guards platforms that do not.
5. The image pattern accepted `library/busybox@sha256:...`, which names no registry and leaves the
   choice to the node's runtime. The first component must now be a host with a dot or a port, or
   `localhost`.

Copilot's second review found two more:

1. A timed-out call with more stdin than a pipe holds, to a kubectl that ignores SIGTERM and never
   reads it, never got SIGKILL: `Process.destroy` closes stdin after signalling and blocked on the
   stuck feeder. Fixed in `subprocess/stop-tree!` (PR #2588), which now signals the process through
   its handle; merged in here.
2. The output-limit test ran GNU `yes` as kubectl on the Ubuntu runner, which rejects the prepended
   `--context` and exits, so CI failed. The test now uses a stand-in that ignores its arguments.

Copilot's third review:

1. A digest-pinned reference that keeps its tag, such as `docker.io/library/busybox:1.37@sha256:...`,
   was refused. A tag before the digest is now allowed; the digest is what is pulled.
2. Node-selector values had to be non-blank, but Kubernetes label values may be empty, as
   node-role labels are. Values may now be empty; keys stay non-blank.
3. A kubectl wrapper that exits while a background child keeps running: not changed, see the known
   limit under Design Notes.

Copilot's fourth review:

1. The SIGTERM grace for a stopped kubectl was a constant in code. It is now
   `:kubernetes/stop-grace-ms` in the settings schema and the shipped EDN (2 s), per rule 007.
2. An overflowing kubectl that ignores SIGTERM could be reported as a timeout: the stop the overflow
   starts takes the grace period, and the deadline could pass first. An overflow already seen is now
   reported as `output-limit-exceeded` whatever ends the wait, except an interrupt.

## Changes in Detail

1. `settings`: an explicit cluster context (never kubectl's current one), a digest-pinned image, a
   RuntimeClass and node selector per offered isolation level, ceilings and kubectl deadlines. A
   dedicated kernel must name a RuntimeClass. `settings/failure` returns an `invalid-settings`
   anomaly. Defaults live in `config/agent-environment-kubernetes/provider.edn`.
2. `manifests`: one namespace labelled with tenant, run, task, lease generation and isolation, and one
   pod that runs non-root, mounts no service-account token, uses emptyDir volumes only (each declared
   once and mounted from that list), has a read-only root filesystem, and names the RuntimeClass and
   node selector its isolation level maps to.
3. `boundary/kubectl`: the one place kubectl runs, always with `--context`, `--kubeconfig` when set,
   and stdin when given. A call that cannot start, outlives its deadline, passes the output limit or
   is interrupted becomes an anomaly (`kubectl-timeout`, `output-limit-exceeded` as `:exhausted`,
   `kubectl-interrupted`), each looked up in one table.
4. `boundary/process`: awaits one started command under one deadline: stdin fed on a daemon thread,
   both streams drained to the byte limit, and on any ending but exit the process tree stopped and
   the drains cancelled. The outcome is data the kubectl namespace translates.
5. `interface`: the settings schema, the shipped defaults and `settings-failure`.
6. Wiring: the agent-environments project (now with `subprocess` and its `config` dependency),
   `workspace.edn`, the dev aliases, and the opt-in profile test, which keeps the brick out of every
   default project.

## Design Notes

kubectl, not `phase-opsv`'s HTTP transport, as PR #2457 decided: the provider must exec into the pod
and stream stdin, which needs the API's streaming subprotocol, and kubectl reads kubeconfig as
operators already use it, including exec credential plugins. The cost is a process per call and a
kubectl binary on the controller's host.

The Kubernetes rule (dewey 320) says to switch context with `kubectl config use-context` before
running kubectl. The provider instead passes `--context` on every call, so it never changes the
shared kubeconfig's current context and cannot act on whichever cluster another process selected.
That meets the rule's intent, the right cluster for every call, without the shared mutation.

Known limit: a child that a kubectl wrapper leaves running after the wrapper exits is reparented
and can no longer be found through the process tree, so a stop does not reach it. The call itself
does not hang, because the JVM closes a process's pipes when it exits. Owning such children would
need a process group, which the JVM cannot create portably (`setsid` is absent on macOS). kubectl
itself does not leave background children, so this applies only to a wrapper an operator configures
as `:kubernetes/kubectl`.

## Testing Plan

1. Brick tests, 8 tests and 28 assertions: settings validation (no context, an unpinned image, a
   pinned image followed by a newline, an image naming no registry, registries with a dot, a port or
   `localhost`, a tag before the digest, a malformed tag, an empty node-selector value allowed and an
   empty key refused, a dedicated kernel without a RuntimeClass) and the manifests (labels, RuntimeClass and
   node selector, no token, emptyDir only, non-root, every mount a declared volume, the node-default
   runtime omitting the RuntimeClass).
2. `kubectl_boundary_test` in the agent-environments project, 9 tests and 18 assertions, runs the
   boundary against real processes standing in for kubectl: the argument vector with and without a
   kubeconfig, stdin, a binary that cannot start, a call past its deadline (its process gone after),
   a stand-in that ignores SIGTERM (killed at its deadline), an endless writer past a 4 KiB limit
   (`output-limit-exceeded`), an interrupted caller (process stopped, interrupt kept), and 4 MiB of
   stdin to a stand-in that ignores SIGTERM and never reads (timed out and killed, no hang), and an
   overflow from a stand-in ignoring SIGTERM whose stop outlasts the deadline (still
   `output-limit-exceeded`). No stand-in process is left running.
3. Mutation checks, each failing the tests named: the image pattern ending in `$` (newline case); the
   old image pattern (registry case); no tag allowed (tag case); non-blank selector values (selector
   test); overflow not stopping the call (limit test); the interrupt not set again (interrupt test);
   the overflow not kept past the deadline (overflow-and-deadline test). Drains awaited without a
   deadline fail nothing on JDK 21, for the reason in Motivation item 4.
4. `poly check`, clj-kondo and stratum-lint are clean; pre-commit passed on every commit.

No CI job runs a cluster, and nothing here is a real EKS or sandboxed-runtime observation.

## Deployment Plan

Nothing deploys. The component is opt-in; no default project depends on it.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439. Depends on PR #2588. Rebuilds part of PR #2457, which this
series supersedes.

## Checklist

- [x] Settings, manifests and the kubectl boundary, with tests
- [x] Gate 1 and gate 2 reviews before the first push
- [x] Copilot round 1: five findings fixed
- [x] Copilot round 2: the stdin hang fixed in PR #2588; the output-limit test portable to GNU `yes`
- [x] Copilot round 3: tagged digests and empty selector values allowed; reparented children noted
- [x] Copilot round 4: the stop grace configurable; an observed overflow kept past the deadline
- [ ] CI green, Copilot threads resolved, squash-merged
