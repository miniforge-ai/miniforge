<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): the Kubernetes executor refuses a task with a repository to clone

## Overview

The Kubernetes executor's acquisition now refuses a task whose env-config carries `:repo-url`, with
`:repo-url-unsupported` and a catalog message, before it creates a Job or calls the cluster. Before, it ran the
task in an empty workspace and its work was lost.

## Motivation

`KubernetesExecutor/acquire-environment!` ignores `:repo-url` and `:branch`. Its Job's workspace is an empty volume,
and nothing clones into it. The OCI executor is different: its acquisition runs `capsule_git/bootstrap-workspace!`,
which clones the repository at the branch, sets the workspace's git identity and records the base commit.

The runner passes `{:repo-url :branch :repo-path}` to every acquisition, so a task given a repository and run on
Kubernetes ran its phases in an empty `/workspace`. Each boundary persist then ran `git add -A` outside a
repository, failed with `:persist-add-failed`, and logged a rejected persist. A plain run lost the work at release.

The CLI cannot reach this today: Kubernetes is selected only when a caller passes `:executor-config {:kubernetes …}`
to `run-pipeline`, and the CLI never does. A caller that does gets Kubernetes first, since the priority is
`[:kubernetes :docker :worktree]`. Cloning in the pod needs a design for getting the git credential into it, so this
PR refuses the task instead.

## Changes in Detail

1. `kubernetes.clj`, `acquire-environment!`: the first case of its `cond` refuses a non-nil `:repo-url` with
   `:repo-url-unsupported`. It runs before the resource and workdir checks, and so before any Job is created or the
   cluster is called. The error does not carry the URL, which can hold a credential.
2. `runtime/messages/en-US.edn`: `:kubernetes/repo-url-unsupported`.
3. `N11-task-capsule-isolation.md` §11.1 (informative): the bootstrap row says the OCI executor clones and the
   Kubernetes executor now refuses a task with `:repo-url`. The gap stays listed.

## Testing Plan

1. JVM, `components/dag-executor`, `kubernetes_job_creation_test`: a task with `:repo-url` is refused as
   `:repo-url-unsupported`, with every provider call (`shell/sh`, `command/run!`, `client/wait-for-pod-ready`)
   stubbed to throw, so no Job is created. The error's printed form does not hold the URL's credential. The
   existing acquisition tests, which pass no `:repo-url`, still create their Job.
2. The other Kubernetes namespaces, unit and integration, and `interface_test` and `executor_test`.
3. Mutant: the refusal removed. The new test must fail.
4. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

### Results

1. `kubernetes_job_creation_test`, `kubernetes_admission_test`, `kubernetes_job_submission_test`,
   `kubernetes_pod_observation_test`, `kubernetes_readiness_test`, `kubernetes_session_mount_test`,
   `kubernetes_readiness_integration_test`, `kubernetes_submission_integration_test`, `interface_test` and
   `executor_test`: 112 tests, 606 assertions, no failure. The new test takes 3.3 ms, warm.
2. With the refusal removed, the new test errors: the acquisition reaches the stubbed provider call (1 error, out
   of 10 tests in `kubernetes_job_creation_test`).
3. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

## Deployment Plan

No configuration change. A caller that configures the Kubernetes executor and gives a task a repository now gets
an error at acquisition instead of a run whose work is lost.

## Related Issues/PRs

1. #3361 refuses, in the same `cond`, a task with parents to merge, which the Kubernetes Job cannot do either.
2. #3366 makes a governed DAG task whose work never reached the remote fail at its end, which a run in an empty
   workspace would also reach.
3. #3387 makes the Kubernetes executor refuse an exec that carries `:credential-env?` or `:git-credentials?`, with
   its own catalog entry. Both PRs change `kubernetes.clj` and the runtime catalog, so whichever lands second merges
   main and keeps both refusals and both messages.

## Checklist

- [x] A Kubernetes acquisition with `:repo-url` is refused before any Job is created, with a catalog message
- [x] The error does not echo the URL
- [x] N11 §11.1 says acquisition now refuses
- [ ] Every Copilot finding fixed or answered
