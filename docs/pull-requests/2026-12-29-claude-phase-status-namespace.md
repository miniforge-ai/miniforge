<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(phase): status predicates move out of the phase registry

## Overview

The phase status predicates move from `phase/registry.clj` into two new namespaces, `phase/status_fields.clj` and
`phase/status.clj`. That takes `registry.clj` from five layers to three, so stratum-lint no longer reports SL003 on it.
The code moves unchanged, and the predicates behave as before.

Base branch: `main`.

## Motivation

- Stratum-lint reports SL003 on `registry.clj` on main: the file uses five layers, and the limit is three.
- The pre-commit stratum check fails any commit that changes a file with SL003. So no commit can change `registry.clj`
  until the file is split.
- The next change needs `registry.clj`: the unknown-phase error will name the phase namespaces the loader skipped
  because their source is not on the classpath.
- Layers 3 and 4 hold only status code, and the status code uses nothing else in the registry.

## Changes in Detail

| File | Change |
|------|--------|
| `components/phase/src/ai/miniforge/phase/status_fields.clj` | New namespace that reads a result map's status fields: `status-keys`, `outer-status` and `completed-with-inner-failure?`, with their private helpers. |
| `components/phase/src/ai/miniforge/phase/status.clj` | New namespace. Layer 0: `already-done-statuses`, `determine-phase-status` and `extract-status`. Layer 1: `succeeded?`, `already-done?`, `succeeded-or-done?`, `failed?` and `retrying?`. |
| `components/phase/src/ai/miniforge/phase/registry.clj` | Drops the status code. The schemas, the defaults registry, the `get-phase-interceptor` multimethod and the registry functions stay. |
| `components/phase/src/ai/miniforge/phase/interface.clj` | The seven status re-exports point at `status/` instead of `registry/`. |

- Every function body is copied unchanged. Only stratum labels, namespace aliases and two docstrings differ.
- The chain from `result-status` up to the five predicates takes five layers in one file. Split at
  `extract-status`, it takes three layers in `status_fields.clj` and two in `status.clj`. Rule 210 asks for a split
  here, not for inlining the helpers to fit three layers.
- `outer-status` and `completed-with-inner-failure?` were private in `registry.clj`. `extract-status` now calls them
  from another namespace, so they are public, each with a docstring. `interface.clj` does not re-export them.
- The removed comment above the predicates said they accept a bare keyword. They never did: `extract-status` on a
  keyword returns nil. The new namespace docstring does not repeat that claim.
- No code outside `interface.clj` calls these functions through `registry`.

## Testing Plan

- The phase component's 11 test namespaces pass, with five namespaces in other bricks that call the predicates through
  the interface: 159 tests, 703 assertions. The other five are `review-repair-loop-test` and
  `verify-failure-modes-test` in phase-software-factory, `configurable-test` and `configurable-dag-stop-test` in
  workflow, and `workflow-runner.execution-test` in the CLI base.
- `interface_test.clj` covers the inner-failure branch. `:completed` over an inner `:error` is failed, and `:completed`
  over an inner `:success` succeeds. `:retrying` over an inner `:error` stays retrying.
- Stratum-lint reports SL003 on main's `registry.clj` and nothing on the four changed files.
- clj-kondo and cljfmt are clean on the four files.

## Deployment Plan

None. The public functions in `ai.miniforge.phase.interface` keep their names and behaviour.

## Related Issues/PRs

None.

## Checklist

- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
