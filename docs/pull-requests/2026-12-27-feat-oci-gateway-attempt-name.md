<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): each OCI acquisition's capsule name carries its launch attempt

## Overview

An OCI capsule's name, which is also its environment id, is now `miniforge-task-`, the first 8 characters of the
task id, `-`, and the launch attempt's UUID as 25 base-36 characters, all of its 128 bits. The gateway's sidecar and
network names derive from the capsule's, so they carry the attempt too. Two acquisitions of one task no longer
share any name. A release of an earlier acquisition, however late, names none of a later one's resources, and a
resource an earlier attempt left does not block a later create. Stacked on #3582.

## Motivation

Copilot's review of #3575 (thread 5068349623) asked for a release handle tied to the acquisition. The capsule's name
was the task id's first 8 characters alone, so every acquisition of a task used the same capsule, sidecar and network
names. The executor keys its gateway records and its release by that name. The operator chose to put the attempt in
the name, so each name, and the release by it, belongs to one acquisition. This PR must be on main before the first
PR that lets a production path set `:model-gateway/backend` (#3575's condition 3).

## Changes in Detail

1. `oci-cli/container`:
   1. `new-attempt`: a new launch attempt's UUID, the acquisition's ownership id.
   2. `attempt-slug`: the attempt's UUID as `attempt-slug-width`, 25, base-36 characters, zero-padded, so every bit
      is kept and two attempts never share it.
   3. `container-name-for` takes the task id and the attempt, and puts the attempt's `attempt-slug` in the name.
   4. The docstrings of `container-name-prefix` and `container-name-uuid-slice` describe the new form.
2. `oci-cli`: `acquire-environment!` makes the attempt first and the capsule's name from it. The session mount uses
   that name, so each acquisition claims its own session directory.
3. N11-delta-2:
   1. §5.8.9's release paragraph says that each acquisition's names hold its ownership id, and what follows from it.
   2. Test Obligation 34 says that a later acquisition of the same task gets names of its own, which survive a
      release of the earlier one, with or without a record.
   3. Annex A's naming bullet gives the new name and `new-attempt`. Its no-record sentence says that
      `check-unowned` looks for its own acquisition's names.
   4. §5.8.9 gives the names' lengths, and says that the gateway's record holds the attempt UUID and each container
      and network carries it in its label, so an operator finds an attempt's resources by that label, not by name.
4. Tests: `oci_cli_test_support.clj` holds a fixed `attempt` and `capsule-name`, the one helper that takes the
   attempt. The gateway, security gate and session mount tests fix `new-attempt` with it and name the capsule
   through the helper.
5. The merge of #3582 brings main's `capsule_time_limit_test` (#3332), which named the capsule from the task id
   alone. It now fixes the attempt for its acquire, so it knows the capsule's name before the acquire, for its
   cleanup.
6. Behaviour change: a second acquisition of a task while its first capsule runs now succeeds, with a capsule
   under another name, where the shared name made its create fail. `capsule_session_mount_test` (#3210) asserted
   the refusal. Its row now says the second acquisition gets its own capsule under another name, the first's
   session files stay readable, and it releases the second capsule. CI failed on that row on this PR's heads
   f48a953f33 and 8b0bee67fc, and it was not caught then.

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
5. Tests: a search of every test and source file for a second acquire of one task, a name built from the task id
   alone, or a release, record or session directory keyed by such a name found one test that relied on it,
   `capsule_session_mount_test` (Change 6). The session mount brick test already fixes the attempt, and the other
   tests that acquire more than once use a new task id each time or another executor.

Nothing relies on it, so no separate per-task claim is added. A claim would not be cheap. The acquire body has
several exits, and wrapping it would reindent about 120 lines.

### Name limits

The sidecar's name is the host in `ANTHROPIC_BASE_URL`, so every name must be a DNS label, at most 63 characters.
The names are now 49 (capsule), 57 (sidecar) and 53 (network) characters long for every attempt. The attempt's 32
hex characters without hyphens would make the sidecar's name 64. None of the runtimes sets a lower limit:

1. Docker: container names must match `^[a-zA-Z0-9][a-zA-Z0-9_.-]+$`, with no length limit. Docker stores a name
   with a leading `/`, and its `ps` name filter matches the name with and without it.
2. Podman: names must match `^[a-zA-Z0-9][a-zA-Z0-9_.-]*$`, with no length limit. Its 15-character limit applies to
   interface names. The gateway network's bridge name comes from the attempt (`bridge-name-for`, at most 13
   characters, 10 of them the attempt's first hex characters), not from the network's name. Two attempts whose
   first 10 hex characters match get the same bridge name. Podman then refuses the second network's create
   (`bridge name ... already in use`), so that acquire fails before its capsule exists. Docker and nerdctl get no
   bridge name from miniforge.
3. nerdctl: container and network names must match `^[a-zA-Z0-9][a-zA-Z0-9_.-]+$`, with no length check.

## Testing Plan

1. New tests:
   1. `gateway-topology-test/test-every-name-is-a-dns-label-each-runtime-accepts`: for a UUID attempt, the all-ones
      UUID and the zero UUID, the capsule's, sidecar's and network's names are 49, 57 and 53 characters long. Each
      is a DNS label and matches the runtimes' name pattern.
   2. `gateway-topology-test/test-an-attempt-is-25-base-36-characters-that-keep-every-bit`: the zero UUID gives 25
      zeros and the all-ones UUID `f5lxx1zz5pnorynqglhzmsp33`; each attempt gives `[0-9a-z]{25}` and reads back as
      its UUID's 128 bits; two attempts one bit apart give two strings and two capsule names.
   3. `oci-cli-gateway-test/test-a-late-release-of-an-earlier-acquisition-leaves-a-later-one`: two acquisitions of
      one task, whose attempts share their first 8 hex characters and differ in their last bit, get different
      capsule names. A second release of the earlier one, after the later one acquired, makes no runtime call naming
      the later capsule and leaves the later gateway's record.
2. 29 dag-executor test namespaces, the set #3575 and #3582 count: 422 tests, 2441 assertions, 0 failures. A
   wrapper around the runtime runner caught any container listing by name that reached the real runtime: none did.
   The project tests `environment-deadline`, `oci-output`, `dir-trust-id-integration`,
   `acquisition-interrupt-integration` and `capsule-time-limit`: 33 tests, 167 assertions, 0 failures. Over six
   passes of the three tests above, the slowest pass after the first took 0.3 ms, 0.4 ms and 1.6 ms; the first passes
   took 11.4 ms, 1.6 ms and 19.6 ms.
3. Mutants of `oci_cli/container.clj`, each caught by the gateway and topology tests:
   1. The attempt left out of `container-name-for`, so two acquisitions share the name: 7 failures.
   2. The attempt's first 8 hex characters in place of `attempt-slug`: 17 failures.
   3. `attempt-slug` without its zero padding: 6 failures.
4. `capsule-time-limit-test` ran against this machine's Podman, client 5.8.2 and machine 5.8.3, with the minimal
   task image already in the store, and passed: the capsule stopped at its deadline and release removed it. No
   gateway sidecar ran. The local Podman store has no gateway image, and none is built or pulled for this PR. On
   the same Podman, a second `network create` with a bridge name already in use failed with exit 125.
5. `capsule_session_mount_test`, Change 6, ran against the same Podman with the minimal task image already in the
   store: 1 test, 20 assertions, 0 failures. No container or network was left.

## Deployment Plan

No config change. Every OCI capsule, gateway or not, now has the longer name, and the name differs for each
acquisition. A script that finds a capsule as `miniforge-task-<8 characters of the task id>` alone no longer finds
it. Nothing in the repo's sources does: `container-name-for` has one caller. The Kubernetes executor's names are
unchanged.

## Related Issues/PRs

1. #3575 thread 5068349623: the release handle this PR provides. #3605 thread 5071710247: the whole attempt in
   the name.
2. #3582: the no-record check, which this is stacked on.
3. #3265: sets `:model-gateway/backend`; it merges only after this is on main.
4. N11-delta-2 §5.8.9 and Test Obligation 34.

## Checklist

1. [x] Failures are data: no catch is added.
2. [x] Runtime argv only; no `:runtime/kind` branch.
3. [x] Annex A updated in this PR.
4. [x] One test helper takes the attempt (`capsule-name`).
5. [ ] Run against a live runtime (Testing Plan, 4).
