<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow-resume): resume a run started on latest on the version it loaded

## Overview

`resolve-workflow-identity` now takes the version a run's machine snapshot
recorded when the run's recorded spec asked for "latest". A version the spec
names still wins, and "latest" is still the answer when neither names one.

## Motivation

A spec run from the CLI that names no workflow version publishes
`:version "latest"` in its `:workflow/started` spec. The workflow context
records the version of the definition it actually loaded as
`:execution/workflow-version`, and that value reaches the checkpointed machine
snapshot. `resolve-workflow-identity` read the spec's `:version` first, so it
returned "latest" for every such run, and the resume loaded the newest
definition instead of the one the run ran.

A checkpoint names the machine state by the phase's position in the pipeline.
When a newer definition inserts a phase, a resumed run's saved state names a
position that no longer holds the phase it was in, and the run fails with
`:missing-current-phase`. Shipping the old definition as a versioned file does
not help while the resume ignores the recorded version.

## Changes in detail

| File | Change |
|------|--------|
| `workflow-resume/definition.clj` | `named-version`: the version a recorded spec names, or nil when it names none or "latest" (string or keyword) |
| `workflow-resume/core.clj` | `resolve-workflow-identity` takes `named-version`, then the snapshot's `:execution/workflow-version`, then "latest"; the docstring states the order and why |
| `workflow-resume/core_test.clj` | Version preference cases, and a reconstruction from a started-event file that asked for "latest" plus a checkpoint that loaded 2.0.0 |

A spec's own concrete version still wins over the snapshot, because it is the
key that picked the definition file when the run started.

Resolution through the loader for the definitions on main:

- Workflows that ship only `<id>-v<version>.edn`: "latest" and the recorded
  version load the same file.
- `simple-test-v1` and `minimal-test-v1`: both values reach the same file
  through the loader's base-file and newest-file fallbacks.
- `simple`: main ships `simple.edn` and `simple-v2.0.0.edn`, both 2.0.0, with
  the same pipeline.

No definition on main loads differently.

## Testing plan

- `ai.miniforge.workflow-resume.core-test`: 33 tests, 105 assertions, 0 failures.
- With `(get workflow-spec :version)` restored in `resolve-workflow-identity`,
  `resolve-workflow-identity-version-test` and
  `a-run-started-on-latest-resumes-on-the-version-it-loaded-test` fail.
- workflow-resume component suite: 39 tests, 0 failures.
- `ai.miniforge.cli.main.commands.resume-test`: 34 tests, 0 failures.

## Deployment plan

No migration. A paused run that started on "latest" resumes on the version its
snapshot recorded; on main that is the same definition it would load today.

## Related work

- miniforge-ai/miniforge#3227 adds a review phase to `:simple` as version
  2.1.0 and keeps 2.0.0. It depends on this change for a 2.0.0 run started on
  "latest" to resume on 2.0.0.

## Checklist

- [x] No commented-out tests
- [x] Tests ship with the change
- [x] Focused PR
