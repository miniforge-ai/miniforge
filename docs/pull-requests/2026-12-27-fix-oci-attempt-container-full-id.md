<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): a launch attempt's containers are listed and removed by full id

## Overview

`remove-attempt-containers` (`oci_cli/container.clj`) lists the containers that carry a launch attempt's label and
removes each one. It now asks the runtime for full container ids (`ps -a -q --no-trunc`), and each `rm -f` names the
full id the list gave.

## Motivation

The lookup and the removal should name a container the same way. The executor's other label-scoped lookups use full
ids: `network.clj` lists networks with `--no-trunc`, and the gateway sidecar's release on #3348 lists its container
with `ps -a -q --no-trunc`. This brings the attempt cleanup that #3253 added into line with them.

## Changes in Detail

1. `container.clj`: `remove-attempt-containers` adds `--no-trunc` to its `ps -a -q --filter label=...` argv. The
   docstring says the list gives full ids and each removal names one. Nothing else changes: a failed list, a failed
   removal and an empty list give the same `:released?` as before.
2. `oci_cli_test.clj`: `a-launch-attempt-labels-its-container-and-removes-only-that-test` expects `--no-trunc` in the
   listing, and its fake runtime lists two 64-character ids. Each `rm -f` must name one of them whole.

## Testing Plan

1. `oci-cli-test`, `oci-cli-fake-runtime-test`, `oci-cli-container-test` and `session-mount-test`: 99 tests, 412
   assertions, 0 failures, on the JVM.
2. Mutants, each caught by a failing test:
   1. `--no-trunc` dropped from the listing.
   2. Each removal given the first 12 characters of the listed id.
3. Docker's and nerdctl's `ps` reference both list `--no-trunc` and `-q`. Podman 5.8 accepts the argv with a label
   filter that matches nothing (exit 0). There was no container in the local store to list, so the 64-character
   output was not checked live.

## Deployment Plan

No config change.

## Related Issues/PRs

1. #3253: added `remove-attempt-containers`.
2. #3348: the gateway sidecar's release, which lists by full id the same way.

## Checklist

1. [x] Runtime argv only; no `:runtime/kind` branch, and the flag is common to Docker, Podman and nerdctl.
2. [x] Failures stay data: the function still returns a result, and no catch is added.
3. [ ] Run against a runtime with a labeled container (Testing Plan, 3).
