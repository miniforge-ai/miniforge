<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): persist and restore run their credentialed git through the config check

## Overview

This PR is stacked on PR #3440, which is stacked on PR #3387. PR #3387
has the OCI executor check the workspace's git config before a
credentialed command, and run the command with the locks. This PR has
the same check also cover persist and restore.

1. A new function in `capsule_git.clj`, `config-checked-exec`, holds the
   check. It first refuses an env that names another repository or the
   system config (`selector-env-failure`, from #3387). It then reads the
   capsule's git version and refuses git older than 2.31, or a version
   it cannot read (`git-version-failure`, from #3387). Then it runs the
   config listing and returns any refusal in place of the command.
   Otherwise it runs the command with `locked-env`.
2. `execute!`'s credentialed branch calls it, with the same arguments as
   before.
3. `workspace-exec-fn`, the exec-fn persist and restore run git through,
   calls it for a network command (`ls-remote`, `push`, `fetch`) given a
   credential. A refusal is that step's result, so persist fails with
   `:persist-pending-failed` and restore with `:restore-fetch-failed`,
   before the network command runs. A network command with no
   credential, and every local command, runs as before.
4. A listing the call's deadline or an interrupt stopped returns its
   exit code and `:timed-out?` as before, with catalog text naming the
   stop as its stderr in place of an empty one. Persist and restore
   report a step's stderr, so their error now says the listing timed
   out or was interrupted. The text holds none of the listing's output.

## Motivation

The credential persist and restore pass to `ls-remote`, `push` and
`fetch` is the same one `execute!` passes to a credentialed command.
With one shared function, both paths run the same listing, refusal and
locks.

## Changes in Detail

| File | Change |
|------|--------|
| `oci_cli/capsule_git.clj` | New `config-checked-exec`, with #3387's `selector-env-failure` and git version read first; `workspace-exec-fn` calls it for a network command with a credential. |
| `runtime/oci_cli.clj` | `execute!`'s credentialed branch calls `config-checked-exec`. |
| `oci_cli/capsule_config.clj` | `stopped-listing` gives the stop catalog text as its stderr. |
| `runtime/messages/en-US.edn` | Two messages: the listing timed out, the listing was interrupted. |
| `runtime/oci_cli_test.clj` | Four new tests; two persist and restore tests get a clean listing in their fixture; `listing-call` takes the capsule's git version. |
| `runtime/oci_cli_capsule_config_test.clj` | The stopped-listing test checks the stderr text. |

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL` set to a file).

1. `test-a-persist-push-is-refused-on-a-disallowed-workspace-key-before-any-push`
   (new): a workspace config that sets `core.pager` makes a pushing
   persist fail with `:persist-pending-failed`. The message names the
   key and not its value, the listing ran, and no `ls-remote` or `push`
   ran.
2. `test-a-restore-fetch-is-refused-on-a-disallowed-workspace-key-before-it-runs`
   (new): the same config makes restore fail with
   `:restore-fetch-failed`, with the same checks, and no `fetch` ran.
3. `persist-workspace-authenticates-remote-calls-only-test` and
   `restore-workspace-fetches-recorded-url-test` keep their names and
   assertions. Their exec stand-in now answers the listing with a clean
   config (`after-clean-listing`).
4. The dag-executor namespaces this touches, and PR #3440's Podman
   project test, which runs the check on a real container.
5. Mutant: `workspace-exec-fn` never calling `config-checked-exec`.
6. `test-a-stopped-listing-fails-persist-and-restore-naming-the-stop`
   (new): a listing stopped by the deadline, and one stopped by an
   interrupt, each make persist fail with `:persist-pending-failed` and
   restore with `:restore-fetch-failed`. The message is the catalog
   text for that stop, it holds none of the listing's output, and no
   network command ran. `test-a-stopped-listing-returns-the-stop-without-its-output`
   also checks the stderr text for each stop.
7. Mutants: the stop's stderr empty again; both stops given the
   timeout's text; no `:timed-out?` on a timed-out listing; an
   interrupted listing not treated as a stop.
8. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.
9. `test-persist-and-restore-refuse-git-older-than-2-31-after-only-the-version-read`
   (new): with the capsule's git at 2.30.9, a pushing persist fails
   with `:persist-pending-failed` and restore with
   `:restore-fetch-failed`, each with the `:git-too-old` text. The
   version read ran, and neither the listing nor a network command did.
10. Mutant: the version read dropped from `config-checked-exec`.

### Results

1. The seven namespaces (`oci-cli-test`, `oci-cli-capsule-config-test`,
   `oci-cli-fake-runtime-test`, `executor-test`, `interface-test`,
   `workspace-test`, `capsule-config-integration-test`): 188 tests, 781
   assertions, 0 failures, 0 errors. The Podman test took 4475 ms; no
   `mf-capsule-config-` container was left afterwards. The two new
   tests each took under 1 ms.
2. The mutant was caught: 6 failures and 2 errors, all in the two new
   tests.
3. After merging #3440's head f09ac747ba, which brings in #3387 and main
   at 730ebcdb06: one conflict, in `capsule_git.clj`'s `ns` requires.
   This PR requires `capsule-config` for `config-checked-exec`, and main
   (#3361) requires `capsule-merge` for `merge-parents!`; both stay. The
   seven namespaces and `capsule-merge-test`: 205 tests, 966 assertions,
   0 failures, 0 errors. The Podman test took 4475 ms and left no
   `mf-capsule-config-` container.
4. After merging #3440's head ac3fa43d35, which brings in #3387 at
   505ea25897 and main at 4aedcdd063, there was one conflict, in
   `oci_cli.clj`:
   1. The `ns` requires. Main's acquisition refer stays, since it no
      longer names `with-acquisition-timeout`. #3387's `capsule-config`
      refer goes, since `execute!` here calls `config-checked-exec`.
   2. `execute!`'s credentialed branch. #3387 added
      `selector-env-failure` before the listing. It now runs first
      inside `config-checked-exec`, so persist and restore's network
      commands get it too.

   The seven namespaces, `capsule-merge-test`, and the dag-executor
   and release-executor namespaces #3387 and #3440 test: 402 tests,
   1985 assertions, 0 failures, 0 errors. The Podman test took
   14503 ms, on a busy host, and left no `mf-capsule-config-`
   container. A mutant, `config-checked-exec` without
   `selector-env-failure`, was caught: 2 failures, in
   `test-a-selector-env-stops-the-command-before-the-listing`.
5. With the stopped listing's text (thread 5061808696): `oci-cli-test`
   83 tests, `sandbox-test` 47, `oci-cli-security-gate-test` 37,
   `interface-test` 33, `workspace-test` 27, `executor-test` 26,
   `core-sandbox-test` 25, `oci-cli-capsule-config-test` 19,
   `capsule-merge-test` 14, `oci-cli-fake-runtime-test` 9,
   `oci-cli-safe-workdir-test` 3 and `capsule-config-integration-test`
   1: 324 tests, 1452 assertions, 0 failures, 0 errors. The new test
   takes 2 ms; the Podman test 2749 ms, and it left no
   `mf-capsule-config-` container. The four mutants were each caught
   and restored: the stderr empty again, 11 failures and 1 error; both
   stops given the timeout's text, 3 failures; no `:timed-out?`, 3; an
   interrupted listing not treated as a stop, 6.
6. After merging #3440's head, which carries #3387's trusted `PATH`
   (2a5a1ef859): the same namespaces, `kubernetes-job-creation-test`
   and `capsule-path-integration-test`, 339 tests, 1604 assertions, 0
   failures, 0 errors. The config check's Podman test took 2833 ms and
   the `PATH` one 3687 ms, and neither left a container.
7. After merging #3440's head 1daf439055, which carries #3387's
   e7fc7d13a4, with the version read in `config-checked-exec` and item
   9's test: `oci-cli-test` 84, `sandbox-test` 49,
   `oci-cli-security-gate-test` 37, `interface-test` 33,
   `workspace-test` 27, `executor-test` 26, `core-sandbox-test` 25,
   `environment-deadline-integration-test` 24,
   `oci-cli-capsule-config-test` 22, `capsule-merge-test` 15,
   `kubernetes-job-creation-test` 13, `oci-cli-fake-runtime-test` 9,
   `oci-cli-path-roots-test` 3, `oci-cli-safe-workdir-test` 3,
   `oci-cli-git-version-test` 2, and
   `acquire-path-roots-integration-test`,
   `capsule-config-integration-test` and
   `capsule-path-integration-test` 1 each: 375 tests, 1786 assertions,
   0 failures, 0 errors. Item 9's test takes under 1 ms. The config
   check's Podman test took 1644 ms and left no container. Item 10's
   mutant was caught, 27 failures: in item 9's test and in three of
   #3387's `execute!` tests,
   `test-a-credentialed-command-runs-only-on-git-2-31-or-newer`,
   `test-a-credentialed-command-runs-only-after-a-clean-workspace-config`
   and `test-a-stopped-listing-stops-the-credentialed-command`.

## Deployment Plan

No configuration change. A persist or restore whose workspace config
the check refuses now fails at its first network command, with the
refusal's text, as `execute!`'s credentialed commands do.

## Related Issues/PRs

1. PR #3387: the check and the locks in `execute!`.
2. PR #3440: release's `gh` commands ask for the check. This PR is
   stacked on it.

## Checklist

1. [x] Apache header present on the changed Clojure files.
2. [x] The refusal reuses #3387's catalog text. The two new messages for a stopped listing are in the catalog.
3. [x] stratum-lint passes on the changed files without warn mode.
4. [x] The new tests take under 100 ms and stay in the component.
5. [x] Results recorded above.
