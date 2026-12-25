<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow): warn when a governed capsule has open egress

## Overview

A governed capsule whose network is not restricted can reach any host. Governed mode now says so each time it
acquires such a capsule. The warning names the capsule and goes to three places:

1. The environment log, at warn level.
2. The run's event stream, as a `:capsule/open-egress` event.
3. The CLI's stderr, in every output mode, as a yellow line that starts with the word "Warning", so the color does
   not carry the meaning alone. `--quiet` hides progress, not this warning, and on stderr it stays out of `--json`'s
   stdout.

All three texts come from message catalogs.

## Motivation

The operator decided that governed mode with open egress must show a clear warning, so that anyone running governed
mode knows it is on. Today every governed capsule runs under `:standard` or with no profile. Both leave it on the
runtime's default network, and no code says so.

This implements N11-delta-2 requirement EG.41 and test obligation TO 43 (§5.8.2). The spec text lands in #3315.

## Changes in Detail

1. dag-executor:
   1. `oci_cli/container.clj`: `open-egress?` (layer 1) is true when a launch plan's security args carry no
      `--network=none`. It reads the args `build-security-args` gives the run, so it cannot disagree with them. No
      profile, `:standard` and `:full` are open; `:restricted` and `:none` are not.
   2. `oci_cli.clj`: `acquire-environment!` records `:egress/open?` on the environment record's metadata, from the
      plan the capsule launched with.
2. event-stream: a `:capsule/open-egress` event carrying `:capsule/id`, built by `capsule-open-egress`. It is
   registered in `event-type-registry.edn`, exported from both interface namespaces and classed `:public` in
   `default-event-privacy`, like other operator alerts. Its message is catalog text.
3. workflow:
   1. `environment_notifications.clj`: `warn-open-egress!` logs the warning and publishes the event when the
      environment's metadata says its egress is open.
   2. `boundary/environment.clj`: `publish-open-egress!`, the best-effort publish `publish-persisted!` also uses.
   3. `runner_environment.clj`: `acquire-execution-environment!` calls `warn-open-egress!` once after a governed
      acquisition, outside the acquisition's `try+`, with the environment logger. It takes `:event-stream` and
      `:run-id` in its options. Local mode does not warn.
   4. `runner_preparation.clj`: `acquire-environment` passes the run's event stream and run id.
4. CLI:
   1. `display_event_line.clj`: `format-warning-line` (layer 0) renders `:capsule/open-egress` in yellow from
      `:workflow-runner/capsule-open-egress`, and is nil for any other event. `format-event-line` does not render it.
   2. `display_progress.clj`: `start-progress!` now subscribes even when `quiet?`, which a run sets for `--quiet`
      and `--json`. A warning line prints on stderr in every mode. A progress line prints on stdout unless
      `quiet?`, as before.
5. Catalogs: `:capsule/open-egress` (event-stream), `:env/open-egress` (workflow) and
   `:workflow-runner/capsule-open-egress` (CLI).

## Testing Plan

1. `oci-cli-security-gate-test` `acquire-records-open-egress-test`: an acquire records `:egress/open?` true for no
   profile, `:standard` and `:full`, and false for `:restricted` and `:none`.
2. `environment-notifications-test`:
   1. A governed acquisition whose capsule reports open egress logs one warning with the catalog text naming the
      capsule, and publishes one `:capsule/open-egress` event for the run.
   2. Closed egress, no report, and a local run warn nowhere.
3. CLI:
   1. `display-test` `open-egress-event-line-names-the-capsule-test`: the warning line for a `:capsule/open-egress`
      event is the catalog warning naming the capsule, and its first visible word is "Warning:". It is not a
      progress line, and another event is not a warning.
   2. `display-output-test` `start-progress-prints-open-egress-on-stderr-in-every-mode-test`: plain, `--quiet` and
      `--json` (which a run passes as quiet) each print the warning once on stderr and never on stdout. A phase
      line still prints on stdout in plain mode, and stdout stays empty under `--quiet` and `--json`.
4. Run together, with the event-stream component's tests (including `event-type-registry-test` and
   `privacy-map-test`), the workflow's environment, runner-environment, runner-preparation and governed tests, the
   dag-executor's `oci-cli-*` tests and the CLI's display tests: 869 tests, 5923 assertions, no failure. Every
   test namespace under the CLI's `workflow_runner`, since `start-progress!` now subscribes in quiet mode too:
   307 tests, 942 assertions, no failure.
5. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning on the changed files.

## Deployment Plan

No configuration change. Every governed run now prints the warning for its capsule until egress is restricted.
`:full` warns as well: it also runs on the default network.

Where it shows: the capsule is acquired before the run publishes `:workflow/started`, so after the run's header
and any preflight output, the warning is the first line of the run, ahead of "workflow started" and every phase.
The CLI line is on stderr in every mode, `--quiet` and `--json` included. The environment log is a stdout logger,
so its warn line prints just before it. A DAG run warns once for each task's capsule, since each task's
sub-workflow acquires its own.

With `--json`, the environment log's line, like every warning that logger writes, still lands on stdout beside
the JSON. That is so on main for every environment warning, and the next PR routes that logger to stderr under
`--json`.

Two governed paths do not warn yet, since they do not report egress:

1. The Kubernetes executor's capsules.
2. The CLI's sandbox path (`setup-sandbox-context`), which acquires its own environment and does not keep its
   metadata.

## Related Issues/PRs

1. #3315 adds N11-delta-2, whose EG.41 and TO 43 this implements.
2. #3316 adds the per-capsule network's lifecycle but does not change the run's args. `open-egress?` treats only
   `--network=none` as closed, so the change that attaches a `:restricted` capsule to that network instead must
   teach `open-egress?` that network too.

## Checklist

- [x] Warning names the capsule and says its egress is open
- [x] Log at warn level, event on the run's stream, CLI progress line
- [x] All text from message catalogs
- [x] No profile and `:standard` warn; `:restricted` and `:none` do not
- [ ] Every Copilot finding fixed or answered
