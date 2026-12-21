<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(phase): stratum metadata for the phase interface and telemetry namespaces

## Overview

`components/phase`'s `interface.clj` and `telemetry.clj` get the layout the
pre-commit stratum-lint autofix writes: a `^{:stratum N}` on every def and the
defs grouped under regenerated `Layer N` headings. No form changes. One comment
the autofix misplaced is moved back by hand, and a `declare` that no longer
declares anything ahead of its definition is removed.

## Motivation

A follow-up change stops the phase interceptors from publishing
`:workflow/phase-started` and `:workflow/phase-completed`. The workflow runner
already publishes both for every phase, so each phase that calls the telemetry
helpers publishes them a second time. That change edits both files.

Both files have `Layer N` headings, so the pre-commit hook's stratum-lint
autofix rewrites them whenever either is staged. Neither carries stratum
metadata today, so the first staged edit to either one pulls in the whole
layout rewrite: about 350 changed lines of reordering and metadata beside the
real edit. Landing
the rewrite on its own keeps that change reviewable, and lets this one be read
as what it is: a reordering.

## How this PR was made

1. `bb lint:stratum-files` (the same `--fix` the pre-commit hook runs) on both
   files, from `main`.
2. A check that every top-level form survived. Both files were read with
   edamame before and after, metadata stripped, and the forms compared as
   multisets: 51 of 51 forms in `interface.clj` and 16 of 16 in
   `telemetry.clj` are identical. Every `;;` comment line is still present.
3. A check of where each comment landed. In `interface.clj` every section
   comment still precedes the same def. In `telemetry.clj` the autofix moved
   `;; Phase lifecycle event emission` and the `declare` of the four milestone
   helpers to the end of the file. The comment is moved back above
   `emit-phase-started!`. The `declare` is removed: the autofix now defines
   the milestone helpers (Layer 1) before their callers (Layer 2), so it
   declares nothing ahead of use.
4. `bb lint:stratum-files` again on the result: no further rewrite, no
   findings.

## Changes in Detail

### `components/phase`

- `interface.clj`: every def gains `^{:stratum N}`, and the headings (two
  `Layer 0`, one `Layer 1`) become one per layer. The re-exports stay in
  Layer 0. `get-phase-interceptor`, `list-phases`, `phase-defaults` and
  `handle-error` call other defs in the file, so they move from under the
  `Layer 0` heading to Layer 1. `build-pipeline` and `validate-pipeline` move
  from `Layer 1` to Layer 2.
- `telemetry.clj`: every def gains `^{:stratum N}` and the six former headings
  (three of them `Layer 0`) become three. The milestone and agent helpers are
  Layer 1; `create-streaming-callback-or-noop`, `emit-phase-started!` and
  `emit-phase-completed!` are Layer 2. The redundant `declare` is removed, as
  above.

## Testing Plan

- `clj-kondo` on both files: 0 errors, 0 warnings.
- `bb lint:stratum-files` on both files: clean, no rewrite.
- The form comparison described above.
- `clojure -M:dev:test` on `ai.miniforge.phase.telemetry-test` and the
  `components/phase` test namespaces.

## Deployment Plan

No runtime change. Merge when the gates pass.

## Related Issues/PRs

- The follow-up that makes the workflow runner the only publisher of the
  phase lifecycle events.
- A companion PR splits `phase-software-factory`'s `plan.clj` and
  `review_convergence.clj`, which that follow-up also edits.

## Checklist

- [x] No behavior change: forms identical before and after
- [x] Comment placement checked by hand
- [x] Stratum-lint clean with no further rewrite
- [x] Commit and PR budgets checked
