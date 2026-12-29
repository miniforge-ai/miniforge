<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase): the phase loader skips a namespace that is not on the classpath

## Overview

The phase loader requires every namespace that a `config/phase/namespaces.edn` on the classpath lists. A project that
leaves out one of the listed bricks failed on its first phase lookup with a `FileNotFoundException`. The loader now
skips a listed namespace that has neither a source file nor a compiled class on the classpath, and records it. The
unknown-phase error names the skipped namespaces. A present namespace that fails to load still throws.

Base branch: `main`.

## Motivation

- `work/tui-phase-loader-classpath.spec.edn` asks for this. The `miniforge-tui` project once failed this way on
  `ai.miniforge.workflow-compliance-scanner.phases`. Adding that brick to the project fixed the TUI, but the loader
  still failed any project that omits a listed brick.
- phase-software-factory's `namespaces.edn` names namespaces in three other components: phase-opsv, workflow and
  workflow-compliance-scanner. A project without one of them could not look up any phase.
- #3705 cleared the SL003 report on `registry.clj` so this change could edit it.

## Changes in Detail

| File | Change |
|------|--------|
| `components/phase/src/ai/miniforge/phase/loader.clj` | Skips a listed namespace with no `.clj`, `.cljc` or `__init.class` file on the classpath. Records `{:loaded [...] :skipped [...]}`; `skipped-phase-namespaces` reads the skipped list. `require-ns!` requires one namespace. |
| `components/phase/src/ai/miniforge/phase/registry.clj` | The unknown-phase error adds the skipped namespaces to its message and to its data, as `:skipped-namespaces`. Its message text comes from the catalog below. |
| `components/phase/src/ai/miniforge/phase/messages.clj`, `components/phase/resources/config/phase/registry-messages/system.edn`, `components/phase/deps.edn` | A system-locale catalog for the unknown-phase message, read through the shared messages component, which the phase component now declares. |
| `components/phase/src/ai/miniforge/phase/interface.clj` | The `ensure-phase-implementations-loaded!` docstring says what it skips and returns. |
| `components/phase/test/ai/miniforge/phase/loader_test.clj` | Tests for a skipped namespace, the unknown-phase error that names it, and a present namespace whose load fails. |
| `components/phase/resources/config/phase/test-optional-namespaces.edn` | Test config: the loader's test namespace and one with no source anywhere. |
| `work/done/tui-phase-loader-classpath.spec.edn`, `work/QUEUE.md` | The spec moves to `work/done`; the queue is regenerated. |
| `work/themes.edn` | The polylith-compliance theme drops its sentence naming this spec as its remaining work. |

- The loader looks for the three files `require` would load, with `io/resource`, and loads nothing to decide. An
  AOT-compiled namespace with no source in the jar still counts as present.
- Every absent namespace counts as optional, so a misspelt entry in `namespaces.edn` is skipped too. A lookup of a phase
  that namespace would register then fails with the unknown-phase error, and the error names the skipped namespace.
- `ensure-phase-implementations-loaded!` returned the vector of namespaces it loaded. It now returns the map above.
  Outside the loader tests, its only callers are in `interface.clj`, and they discard the value.
- The unknown-phase message was raw text in `registry.clj`. It is runtime output about a workflow's phase config, so
  it moves to a system-locale catalog with the new skipped-namespaces label. The catalog lives at
  `config/phase/registry-messages/` because phase-software-factory already ships `config/phase/messages/system.edn`.
- `require-ns!` is public so a test can make a present namespace's load fail without a source file that throws.
- A failed load still leaves nothing recorded, so the next call tries again. The existing concurrency test still pins
  that a second caller waits for the first and the namespaces load once.

## Testing Plan

- The phase component's 11 test namespaces pass, with five namespaces in other bricks that run phases through the
  interface: 161 tests, 708 assertions, 0 failures. The five are `review-repair-loop-test` and
  `verify-failure-modes-test` in phase-software-factory, `configurable-test` and `configurable-dag-stop-test` in
  workflow, and `workflow-runner.execution-test` in the CLI base.
- Against main's loader, the skip test errors with `FileNotFoundException` on the absent namespace. The concurrency
  test fails there too, because it now expects the map. The load-error test redefines `require-ns!`, which main does not
  have. It pins behaviour main already had.
- Stratum-lint, clj-kondo and cljfmt are clean on the changed Clojure files. `bb check:resource-collisions` passes: no
  resource path is shipped twice.
- Not checked here: the spec's last criterion, that dogfood verification no longer reports the TUI classpath error.
  The TUI project already carries the brick that caused it.

## Deployment Plan

None.

## Related Issues/PRs

This change follows #3705, which split `registry.clj` so this change could edit it.

## Checklist

- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
