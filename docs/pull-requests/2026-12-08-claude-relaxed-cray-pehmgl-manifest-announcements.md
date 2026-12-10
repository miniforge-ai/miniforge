<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a run's manifest does not hide where it checkpoints

## Overview

The checkpoint announcement lookup read every `*.json` file in a run's
events directory and treated any name with no recorded time as an
unknown file. The event-stream manifest (`manifest.json`) lives in that
directory, so every run with one looked uncertain: when the run had no
checkpoint under the default root, `workflow/run-checkpoint-root`
returned an `:unavailable` anomaly instead of the announced root, or nil
when there was none. The lookup now skips the manifest.

## Motivation

`bases/cli` has had no `:test` alias, so `poly test :all` has not run its
tests. Run from the workspace root, `ai.miniforge.cli.workflow-runner.resume-records-test/a-live-target-test`
fails on main: after it writes a lapsed or completed `manifest.json` for
a run, `resume-records/target-live?` still answers true. The cause is
this lookup, not the test.

The event-stream file sink and its manifest module share the run
directory (`sinks/live-workflow-dir`: "an in-flight workflow's event
files + manifest"), and archival moves them together. In
`checkpoint-event-files/ordered-groups`, `manifest.json` matches neither
event filename grammar, so the whole lookup was `:unknown`. For a run
with no checkpoint under the default root, that meant:

- `miniforge resume` refused it ("Cannot tell where run ... is
  checkpointed") unless given `--force`, and `--pin` reported a failed
  pin.
- `resume-records/target-live?` counts an unreadable root as live, so
  `resume-launcher/launch!` refused every retry of it with
  `:resume-target-live`.
- The `::checkpoint` retention hold kept its archived events past their
  TTL.

An unrecognized file name still makes the lookup uncertain
(`unknown-or-malformed-filename-times-preserve-uncertainty`); only the
manifest's own name is skipped.

## Changes in Detail

- `event-stream/sinks/cleanup.clj`: `manifest-filename` is public. It
  reads the name from `config/event-stream/manifest-defaults.edn` and
  loads under Babashka, which `event-stream/manifest.clj` does not.
- `event-stream/interface.clj`: exports `manifest-filename`, so a
  component reading a workflow's events directory can tell the manifest
  from an event. The name is already a cross-repo contract (the Rust
  consumer looks for it on disk).
- `workflow/boundary/checkpoint_event_files.clj`: `event-files` drops the
  file `manifest-file?` names before `ordered-groups` reads file times.

## Behaviour change

For a run whose checkpoint is not under the default root:

- with announcements, `run-checkpoint-root` returns the announced root;
- with none, it returns nil, so `resume` checks the default root,
  `target-live?` looks at the owner lock there, and the retention hold
  lets the archived events expire on their TTL.

A run checkpointed under the default root is unchanged: the lookup is
not reached.

## Testing Plan

- New: `checkpoint-announcement-order-test/the-run-manifest-beside-the-events-is-not-an-unknown-file`
  puts a `manifest.json` beside two announcements and expects the newer
  one. It fails on main (`announcements/latest` is `:unknown`) and passes
  here.
- `resume-records-test/a-live-target-test` (cli; runs under poly once the
  next PR adds the base's `:test` alias) fails on main with 3 failures
  and passes here.
- `clojure -M:dev:test` run of both namespaces: 18 tests, 0 failures.
- `bb pre-commit` on the staged change.

## Deployment Plan

Ships with the next CLI release. No migration: existing run directories
are read correctly as they are.

## Related Issues/PRs

- Follow-up on this branch: `:test` aliases for `bases/cli`,
  `bases/lsp-mcp-bridge` and `bases/mcp-context-server`, with fixes for
  their other tests that fail on main. It depends on this PR.

## Checklist

- [x] Regression test fails on main, passes here
- [x] Behaviour change described
- [x] `bb pre-commit`
- [ ] CI green
- [ ] Copilot review addressed
