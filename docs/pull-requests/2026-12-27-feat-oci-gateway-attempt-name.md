<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): each OCI acquisition's capsule name carries its launch attempt

## Overview

An OCI capsule's name, which is also its environment id, is now `miniforge-task-`, the first 8 characters of the
task id, `-`, and the first 8 characters of the launch attempt's UUID. The gateway's sidecar and network names derive
from the capsule's, so they carry the attempt too. Two acquisitions of one task no longer share any name. A release of
an earlier acquisition, however late, names none of a later one's resources, and a resource an earlier attempt left
does not block a later create. Stacked on #3582.

## Motivation

Copilot's review of #3575 (thread 5068349623) asked for a release handle tied to the acquisition. The capsule's name
was the task id's first 8 characters alone, so every acquisition of a task used the same capsule, sidecar and network
names. The executor keys its gateway records and its release by that name. The operator chose to put the attempt in
the name, so each name, and the release by it, belongs to one acquisition. This PR must be on main before the first
PR that lets a production path set `:model-gateway/backend` (#3575's condition 3).

## Changes in Detail

1. `oci-cli/container`:
   1. `new-attempt`: a new launch attempt's UUID, the acquisition's ownership id.
   2. `container-name-for` takes the task id and the attempt.
   3. The docstrings of `container-name-prefix` and `container-name-uuid-slice` describe the new form.
2. `oci-cli`: `acquire-environment!` makes the attempt first and the capsule's name from it. The session mount uses
   that name, so each acquisition claims its own session directory.
3. N11-delta-2:
   1. §5.8.9's release paragraph says that each acquisition's names hold its ownership id, and what follows from it.
   2. Test Obligation 34 says that a later acquisition of the same task gets names of its own, which survive a
      release of the earlier one, with or without a record.
   3. Annex A's naming bullet gives the new name and `new-attempt`. Its no-record sentence says that
      `check-unowned` looks for its own acquisition's names.
4. Tests: `oci_cli_test_support.clj` holds a fixed `attempt` and `capsule-name`, the one helper that takes the
   attempt. The gateway, security gate and session mount tests fix `new-attempt` with it and name the capsule
   through the helper.

### What relied on one name per task

The release handle decision asked whether anything relies on per-task exclusion, which a shared name gave by
accident: a second create of the same name fails while the first capsule exists. What was checked:

1. `claim-dir!` (#3210) claims a session directory by the capsule's name under one executor's session root, a
   temporary directory per JVM. It keeps two acquisitions in one executor from sharing a directory, and it still
   does: each name now claims its own. It was not written to keep a second acquisition of a task out.
2. Across processes, the run owner lock (`workflow/run_owner_lock.clj`) keeps one owner per run.
3. The workflow acquires one environment per run, with the workflow id as the task id
   (`governed_environment/acquire!`, `runner_environment`). DAG sub-workflows acquire their own.
   `with-environment` and the CLI sandbox pass a new random UUID.
4. Nothing retries an acquisition after a timeout.

Nothing relies on it, so no separate per-task claim is added. A claim would not be cheap. The acquire body has
several exits, and wrapping it would reindent about 120 lines.

### Name limits

The sidecar's name is the host in `ANTHROPIC_BASE_URL`, so every name must be a DNS label, at most 63 characters.
The names are now 32 (capsule), 40 (sidecar) and 36 (network) characters long. None of the runtimes sets a lower
limit:

1. Docker: container names must match `^[a-zA-Z0-9][a-zA-Z0-9_.-]+$`, with no length limit. Docker stores a name
   with a leading `/`, and its `ps` name filter matches the name with and without it.
2. Podman: names must match `^[a-zA-Z0-9][a-zA-Z0-9_.-]*$`, with no length limit. Its 15-character limit applies to
   interface names. The gateway network's bridge name comes from the attempt (`bridge-name-for`, at most 13
   characters), not from the network's name.
3. nerdctl: container and network names must match `^[a-zA-Z0-9][a-zA-Z0-9_.-]+$`, with no length check.

## Testing Plan

1. New tests:
   1. `gateway-topology-test/test-every-name-is-a-dns-label-each-runtime-accepts`: the capsule's, sidecar's and
      network's names for a UUID task id and attempt are 32, 40 and 36 characters long. Each is a DNS label and
      matches the runtimes' name pattern.
   2. `oci-cli-gateway-test/test-a-late-release-of-an-earlier-acquisition-leaves-a-later-one`: two acquisitions of
      one task get different capsule names. A second release of the earlier one, after the later one acquired, makes
      no runtime call naming the later capsule and leaves the later gateway's record.
2. 27 dag-executor test namespaces, #3582's 26 and `environment-deadline-test`: 374 tests, 2126 assertions,
   0 failures. The project tests `environment-deadline` and `oci-output`, on fake runtimes: 27 tests, 86 assertions,
   0 failures. The slowest new test takes 4 ms.
3. Mutant: the attempt left out of `container-name-for`, so two acquisitions share the name. Three tests fail.
4. No live runtime check. The local Podman store has no gateway image, and none is built or pulled for this PR.

## Deployment Plan

No config change. Every OCI capsule, gateway or not, now has the longer name, and the name differs for each
acquisition. A script that finds a capsule as `miniforge-task-<8 characters of the task id>` alone no longer finds
it. Nothing in the repo's sources does: `container-name-for` has one caller. The Kubernetes executor's names are
unchanged.

## Related Issues/PRs

1. #3575 thread 5068349623: the release handle this PR provides.
2. #3582: the no-record check, which this is stacked on.
3. #3265: sets `:model-gateway/backend`; it merges only after this is on main.
4. N11-delta-2 §5.8.9 and Test Obligation 34.

## Checklist

1. [x] Failures are data: no catch is added.
2. [x] Runtime argv only; no `:runtime/kind` branch.
3. [x] Annex A updated in this PR.
4. [x] One test helper takes the attempt (`capsule-name`).
5. [ ] Run against a live runtime (Testing Plan, 4).
