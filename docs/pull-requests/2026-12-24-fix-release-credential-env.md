<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): a release command given an env asks for the capsule config check

## Overview

This PR is stacked on PR #3387, which has the OCI executor check the
workspace's git config before a credentialed command
(`:git-credentials?` or `:credential-env?`).

1. The release's `sandbox.commands/exec!` adds `:credential-env? true`
   to a command whose opts carry a non-empty `:env`. The release gives a
   command an `:env` only to pass a credential: `GH_TOKEN` for `gh`, or
   a token's git config for the push retry. So each such command, `gh`
   included, now gets the check and runs with the locks.
2. The Kubernetes executor refuses a credentialed command with
   `:credential-unsupported` and catalog text, before any `kubectl`
   call. It does not check the pod's workspace config. Its refusal of a
   task with a `:repo-url` (#3405) stays as it is. Its exec
   (`kubernetes_exec`) never reads `:env`, so before this PR such a
   command ran with its `GH_TOKEN` dropped. A Kubernetes release that
   passes a token now fails, saying why, where before it ran without
   the token.
3. A project test runs the check on a real Podman, in each local task
   image.

The worktree executor, which runs in unisolated host mode on the user's
own checkout, is unchanged.

## Motivation

PR #3387 checks a command whose opts say it carries a credential.
Release puts `GH_TOKEN` in `:env` for its `gh` commands without
`:git-credentials?`, so `exec!` now says so. The Kubernetes executor
has no check, so it refuses such a command rather than running it.

## Changes in Detail

| File | Change |
|------|--------|
| `release_executor/sandbox/commands.clj` | `exec!` adds `:credential-env?` when opts carry an `:env`. |
| `protocols/impl/kubernetes.clj` | `execute!` refuses a credentialed command. |
| `runtime/messages/en-US.edn` | `:kubernetes/credential-unsupported`, beside #3405's `:kubernetes/repo-url-unsupported`. |
| `protocols/executor.clj` | The opts docstring says an isolating executor checks the config or refuses the command. |
| `sandbox_test.clj` | New `test-a-command-given-an-env-is-marked-as-carrying-a-credential`. |
| `kubernetes_job_creation_test.clj` | New `test-a-command-with-a-credential-is-refused-before-any-kubectl-call`. |
| `capsule_config_integration_test.clj` (new, project test) | The check on a real Podman. |

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL` set to a file).

1. `test-a-command-given-an-env-is-marked-as-carrying-a-credential`
   (new): a command given an `:env` reaches the executor with it and
   `:credential-env? true`; a command with no `:env`, or an empty one,
   has no `:credential-env?`.
2. `test-a-command-with-a-credential-is-refused-before-any-kubectl-call`
   (new): with either flag, `:credential-unsupported` and its catalog
   text, and no `kubectl` call.
3. `test-a-cloned-workspace-runs-locked-and-a-planted-key-refuses`
   (new, project test): in each local task image, as uid 1000, a
   workspace that git cloned, with the bootstrap's identity and an https
   origin, passes the check. The command runs with submodule recursion
   off and the http transport refused. Once the workspace sets a key
   outside the allowlist, the command is refused, naming the key and
   not its value. It uses a fake token, runs only where Podman answers
   and the image is local (`--pull=never`), and removes its container.
   CI builds no task image, so CI skips it.
4. The release-executor and Kubernetes namespaces this touches.
5. Mutants, each must be caught: `exec!` never adding the flag,
   `credentialed?` reading only `:git-credentials?`, and the Kubernetes
   executor never refusing.
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

### Results

1. The six namespaces (`sandbox-test`, `kubernetes-job-creation-test`,
   `capsule-config-integration-test`, `oci-cli-capsule-config-test`,
   `core-pipeline-test`, `core-sandbox-test`): 163 tests, 638
   assertions, 0 failures, 0 errors. The Podman test ran against both
   local images and took 2935 ms; no `mf-capsule-config-` container was
   left afterwards.
2. Mutants, each caught:
   1. `exec!` never adding the flag: 1 failure, in the sandbox test;
   2. `credentialed?` reading only `:git-credentials?`: 8 failures in
      the Podman test and 1 error in the Kubernetes test, where the
      test's I/O guard stops the `kubectl` call;
   3. the Kubernetes executor never refusing: 1 error in the Kubernetes
      test, from the same guard.
3. After merging #3387's head 9e64acb0e0, which brings in main at
   730ebcdb06: the six namespaces and `oci-cli-test`, 248 tests, 936
   assertions, 0 failures, 0 errors. The Podman test ran against both
   local images in 2781 ms, with 16 assertions, and left no
   `mf-capsule-config-` container.
4. After merging #3387's head 505ea25897, which brings in main at
   4aedcdd063 and #3387's selector-variable check: the six namespaces,
   `oci-cli-test`, `oci-cli-fake-runtime-test`, `git-test`,
   `pr-lookup-test` and `environment-deadline-integration-test`, 322
   tests, 1380 assertions, 0 failures, 0 errors. The Podman test ran
   against both local images in 5949 ms and left no
   `mf-capsule-config-` container.
5. After merging #3387's head 2a5a1ef859, the trusted `PATH`: the same
   namespaces and `capsule-path-integration-test`, 324 tests, 1402
   assertions, 0 failures, 0 errors. The config check's Podman test took
   2820 ms and the `PATH` one 4118 ms, and neither left a container.

## Deployment Plan

No configuration change. A release on the Kubernetes executor now gets
`:credential-unsupported` for its credentialed commands, where before
they ran without the token.

## Related Issues/PRs

1. PR #3387: the check in the OCI executor. This PR is stacked on it.
2. PR #3405, merged: the Kubernetes executor refuses a task with a
   repository to clone, in `acquire-environment!`, with its own catalog
   entry. This PR came second, so it keeps both refusals and both
   catalog entries; #3387's merge of main brought in #3405's.

## Checklist

1. [x] Apache header on the new Clojure file.
2. [x] Catalog text for the refusal.
3. [x] stratum-lint passes on the changed files without warn mode.
4. [x] The test of 100 ms or more is under `projects/miniforge/test`.
5. [ ] Results recorded above.
