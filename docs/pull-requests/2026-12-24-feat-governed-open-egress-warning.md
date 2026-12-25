<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow): warn when a governed capsule has open egress

## Overview

A governed capsule whose network is not restricted can reach any host. Governed mode now says so for each such
capsule a run uses, whether the run acquired it or its caller did, as `mf run --sandbox` does. A capsule that does
not report its egress gets a second text: its egress could not be confirmed as restricted. The warning names the
capsule and goes to three places:

1. The environment log, at warn level.
2. The run's event stream, as a `:capsule/open-egress` event.
3. The CLI's stderr, as a yellow line that starts with the word "Warning", so the color does not carry the meaning
   alone. It prints whether or not progress is quiet, and never on stdout.

All texts come from message catalogs.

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
   3. `runner_environment.clj`: `acquire-execution-environment!` warns once after a governed acquisition, outside
      the acquisition's `try+`, with the environment logger. It takes `:event-stream` and `:run-id` in its options.
      Local mode does not warn. The runner installs its own cleanup only after acquisition returns, so
      `warn-acquired-egress!` guards the warning: if it throws, as its publication does on an interrupt, it releases
      the capsule and its host worktree (`release-acquired!`) before the cause propagates. It does so through
      `cleanup/after-failure!`, which keeps the original failure and the thread's interrupt flag.
   4. `runner_preparation.clj`: `acquire-environment` passes the run's event stream and run id.
4. CLI:
   1. `display_event_line.clj`: `format-warning-line` (layer 0) renders `:capsule/open-egress` in yellow from
      `:workflow-runner/capsule-open-egress`, and is nil for any other event. `format-event-line` does not render it.
   2. `display_progress.clj`: `start-progress!` now subscribes even when `quiet?`, which a run sets for `--quiet`
      and `--json`. A warning line prints on stderr in every mode. A progress line prints on stdout unless
      `quiet?`, as before.
5. Catalogs: `:capsule/open-egress` (event-stream), `:env/open-egress` (workflow) and
   `:workflow-runner/capsule-open-egress` (CLI), each with an `egress-unconfirmed` variant (item 6).
6. Pre-acquired capsules, after the security review of the first push. `mf run --sandbox` acquires its capsule in
   the CLI (`prepare-sandbox` calls `dag/acquire-environment!`) and passes `:executor` and `:environment-id` to the
   run. `acquire-environment` then took its pre-acquired branch, `[nil opts]`, so `acquire-execution-environment!`
   and its warning never ran: a governed `--sandbox` run with open egress printed nothing. Now:
   1. CLI `sandbox.clj`: `prepare-sandbox` also returns the capsule record's `:metadata` as
      `:environment-metadata`, and `setup-sandbox-context` puts it on the run's context, which the runner already
      reads. The runner keeps it as `:execution/environment-metadata`, as for a capsule it acquires itself, so a
      `--sandbox` run, local or governed, now also checkpoints it and records the capsule's
      `:evidence/image-digest` in its output.
   2. workflow `runner_environment.clj`: `warn-pre-acquired-egress!` (layer 1) calls `warn-open-egress!` for the
      pre-acquired capsule when the run is governed. `runner_preparation.clj` `acquire-environment` calls it in the
      pre-acquired branch when the options carry `:executor` and `:environment-id`. The capsule belongs to the
      caller, which releases it: `mf run --sandbox` does so in `execute-with-events`' `finally`.
   3. `warn-open-egress!` warns for `:egress/open?` true, says nothing for false, and treats any other value, or
      none, as not confirmed restricted. That case has its own catalog text (`:env/egress-unconfirmed`,
      `:capsule/egress-unconfirmed`, `:workflow-runner/capsule-egress-unconfirmed`) instead of claiming open
      egress. This holds on both paths, so a capsule from an executor that records no egress, such as the
      Kubernetes one, now warns with that text.
   4. The event carries `:egress/status`, `:open` or `:unconfirmed`. `capsule-open-egress` takes it as a fourth
      argument, and the CLI picks its line by it.

## Testing Plan

1. `oci-cli-security-gate-test` `acquire-records-open-egress-test`: an acquire records `:egress/open?` true for no
   profile, `:standard` and `:full`, and false for `:restricted` and `:none`.
2. `environment-notifications-test`:
   1. A governed acquisition whose capsule reports open egress logs one warning with the catalog text naming the
      capsule, and publishes one `:capsule/open-egress` event for the run.
   2. A governed acquisition whose capsule reports no egress logs and publishes the unconfirmed text instead.
   3. Closed egress and a local run warn nowhere, and neither does no environment.
   4. A governed acquisition whose warning publication is interrupted releases both the capsule and its host
      worktree, and the same exception propagates with the thread's interrupt flag set.
   5. A pre-acquired governed capsule warns once by its metadata: open egress with the open text, no metadata with
      the unconfirmed text. Nothing more is acquired. Closed egress, and a local run either way, warn nowhere.
3. CLI:
   1. `display-test` `open-egress-event-line-names-the-capsule-test`: the warning line for a `:capsule/open-egress`
      event is the catalog warning naming the capsule, and its first visible word is "Warning:". It is not a
      progress line, and another event is not a warning.
   2. `display-test` also: for `:egress/status :unconfirmed` the line is the unconfirmed text, not "has open egress".
   3. `display-output-test` `start-progress-prints-open-egress-on-stderr-in-every-mode-test`: quiet or not,
      `start-progress!` prints the warning once on stderr and never on stdout. A phase line still prints on stdout
      when not quiet, and stdout stays empty when quiet.
   4. `sandbox-test` `setup-sandbox-context-carries-the-capsule-metadata-test`: the acquired capsule's metadata
      reaches the run's context.
   5. `governed-egress-warning-integration-test`, under `projects/miniforge/test`: a governed `mf run`, with and
      without `--sandbox`, prints the capsule's warning on stderr exactly once. It runs `run-workflow-from-spec!`
      through `spec-run-harness` with the real `start-progress!` and the runner's own `acquire-environment`, the
      container runtime stubbed, so it fails if the CLI subscribed after the environment step. That step has no
      interface function, so the test requires `runner-preparation`. It takes about 490 ms warm, so it is a project
      test, and `projects/miniforge/deps.edn` adds `bases/cli/test` to the `:integration` paths so the harness
      loads. `bb test:integration` discovers tests only under the project's `test` and `integration`, so the CLI's
      own tests do not run twice. `test-runner-test` pins the `:integration` paths, so its list gains the same entry.
4. On the final state: the workflow's environment, preparation, governed, `runner-extended` and `host-restore`
   tests, every event-stream test (including `event-type-registry-test` and `privacy-map-test`), and the CLI's
   display and sandbox tests: 798 tests, 5984 assertions, no failure. The project test with
   `resume-repo-worktree-integration-test`: 2 tests, 8 assertions, no failure.
5. On an earlier state, which differed only in how `warn-open-egress!` reads a non-boolean `:egress/open?` and in
   where the run-level test lived: the whole workflow component suite, every event-stream test, every test
   namespace under the CLI's `workflow_runner`, and the dag-executor's `oci-cli-*` tests. 2282 tests, 11636
   assertions, one failure and one error, both in `runner-checkpoint-test`
   `the-announced-path-is-absolute-for-a-relative-root`. That test fails the same way on main (0666a853e) on this
   host, so this PR does not cause it.
6. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning on the changed files.

## Deployment Plan

No configuration change. Every governed run now prints the warning for its capsule until egress is restricted.
`:full` warns as well: it also runs on the default network.

Where it shows: the run's environment step comes before the run publishes `:workflow/started`, so after the run's
header and any preflight output, the warning is the first line of the run, ahead of "workflow started" and every
phase. With `--sandbox` it follows the sandbox setup lines. The CLI line is on stderr. The environment log is a
stdout logger, so its warn line prints just before it. A DAG run warns once for each task's capsule, since each
task's sub-workflow acquires its own; a sub-workflow is not given its parent's capsule.

Output modes: a governed run comes only from `mf run <spec>`, which runs with neither `--quiet` nor `--json`
(`run-spec-workflow` passes `:quiet false`). The named-workflow path that has `--json` runs local only, and chain,
plan and resume refuse governed mode. So no governed run writes JSON on stdout today. `start-progress!` still
prints the warning on stderr when it is quiet, for when a governed path gains those modes.

A Kubernetes capsule records no egress, so it warns that its egress could not be confirmed as restricted.

Known limit: on a current-profile event stream (`create-current-event-stream`) the `:capsule/open-egress` event, and
with it the CLI warning, is not delivered, and only the log line fires. That stream admits only its typed drafts, and
it has none for this event yet. No run gets such a stream today: every CLI run, governed or not, gets
`es/create-event-stream`. `:workflow/workspace-persisted` has the same gap on main, and the `:oci/container-*`
constructors build the same envelope, though nothing publishes them today. Current-profile drafts for these events go
in their own event-stream PR, which must land before any workflow run gets a current stream.

## Related Issues/PRs

1. #3315 adds N11-delta-2, whose EG.41 and TO 43 (§5.8.2) this implements. This PR cites them, so it merges after
   #3315.
2. #3316 adds the per-capsule network's lifecycle but does not change the run's args. `open-egress?` treats only
   `--network=none` as closed, so the change that attaches a `:restricted` capsule to that network instead must
   teach `open-egress?` that network too.
3. `fix/cli-sandbox-deadline` also edits `prepare-sandbox`. Whichever of the two merges second merges main and
   keeps both changes.

## Checklist

- [x] Warning names the capsule and says its egress is open
- [x] Log at warn level, event on the run's stream, CLI progress line
- [x] All text from message catalogs
- [x] No profile and `:standard` warn; `:restricted` and `:none` do not
- [x] A pre-acquired governed capsule (`mf run --sandbox`) warns; no egress report warns as unconfirmed
- [ ] Every Copilot finding fixed or answered
