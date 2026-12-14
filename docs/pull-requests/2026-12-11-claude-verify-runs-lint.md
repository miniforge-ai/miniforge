<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(verify): verify runs `:lint` in place of `:pre-verify-lint`

## Overview

Verify's default gates change from `[:pre-verify-lint :tests-pass :policy-verify]`
to `[:lint :tests-pass :policy-verify]`. Verify now runs the linters the
repository declares in `.miniforge/config.edn` over the task's changed files.
That is the same declaration and check implement runs since #2793.

The `:pre-verify-lint` gate, its technology detection and its tests are
deleted.

## Motivation

The brief's second "done when" reads: "The verify-phase pre-verify-lint lints
at least the task's Clojure files in a Polylith layout." On main,
`:pre-verify-lint` linted nothing in verify:

1. It chose technologies from the artifact's `:code/files`. Verify's gate
   artifact is `{:verify/tests-passed? bool}` (`verify.clj` `gate-output`), which
   holds no files. With no technologies, `connector-linter/run-all` filters out
   every fingerprint (`lintable-tech`) and runs no linter.
2. Given files, its `:clojure` fingerprint runs `clj-kondo --lint src`. A
   Polylith workspace has no root `src`, so clj-kondo lints no file.
3. The other fingerprints run linters the repository never chose (ruff,
   eslint, golangci-lint) over the whole repo, and
   `linter-mappings.edn` maps their warnings to `:high`. Pre-existing
   warnings would fail verify.

The operator's decisions for this work, recorded in #2793: linters come from
config, not code; one gate reads one declaration; verify lints the changed
files.

## Changes in Detail

1. **`phase/defaults.edn`**: verify's gates are `[:lint :tests-pass
   :policy-verify]`. Its comment says gates run after the phase, so after
   the tests. `verify.clj`'s docstring names the new vector.
2. **Deleted**: `gate/pre_verify_lint.clj`,
   `gate/pre_verify_lint/{execution,technology}.clj`, their three test
   namespaces, the `:pre-verify-lint/description` message, and the require
   in `gate/interface.clj`.
3. **`gate/deps.edn`** drops `connector-linter`, `repo-analyzer` and
   `policy-clause`. Only `pre_verify_lint` required them; gate still reaches
   `policy-clause` through `policy-pack`. The projects keep both other
   bricks for the CLI: its `init`, `scan` and `etl repo` commands require
   `repo-analyzer`, and `scan` also requires `connector-linter`. The
   comments in `bb.edn` and `projects/miniforge/deps.edn` now say so.
4. **How verify's lint finds its base.** Verify's artifact names no base.
   `git-change/base-candidates` falls back to the environment's
   `[:execution/environment-metadata :base-sha]`. Both executors record
   it: worktree `provision.clj` and capsule `capsule_git.clj`.
5. **`work/policy-gate-compiler.spec.edn`**: removes the sentence asking to
   reuse "the clj-kondo invocation gate `:pre-verify-lint` already makes".
   That gate is gone.

## Behaviour changes

- **In this repository**, verify runs clj-kondo (`bb lint:kondo-files`) over
  the task's changed files, so a verify costs about 5 s more. Verify writes
  no files. After an implement that ran `:lint` against the same
  declaration, verify's run repeats a passing check. It catches errors only
  in a workflow whose implement gates leave `:lint` out.
- **A verify `:lint` denial** fails the verify phase, as any verify gate
  failure does. Its errors ride `:phase/gate-failures`.
- **Without a base** (no base refs and no environment base SHA), verify's
  `:lint` passes with a `:lint-skipped` warning in `:phase/gate-warnings`.
- **Repos that declare no linter** get no lint in verify. On main they got
  none either, for the reasons above.
- **A workflow config that names `:pre-verify-lint`** now gets an
  `:unknown-gate` failure. No shipped workflow names it.

## What this does not change

- `gate/capabilities.clj`'s namespace docstring says gate depends on
  policy-pack "transitively via connector-linter". That path is gone; the
  direct dependency remains. Any edit to that file trips stratum-lint SL003
  (7 layers). The follow-up that splits the file rewrites this docstring.

## Testing Plan

- **`lint/check_test.clj`** `test-verify-lints-from-the-environment-base`:
  verify's artifact with the environment's base SHA runs the declared
  linter. Without a base, the gate skips with a warning.
- **`lint_integration_test.clj`**: in a detached worktree of this
  repository (a Polylith layout), verify's artifact with the environment's
  base SHA is denied for run 27's `defonce`, naming the file.
- **Pins updated**: `verify_test` (three places), phase `registry_test`
  fixtures, and gate `registry_test`'s shipped-gate references.
- **Runs**:
  - Every gate component test namespace, `verify-test` and phase
    `registry-test`: 354 tests pass under a UTF-8 locale.
  - `lint-integration-test`: 4 tests pass.
  - `bb pre-commit` passes on each commit. `bb pr-budget`: 195 / 600 before
    this doc.

## Deployment Plan

Merges to main. No migration.

## Related

- #2793: `:lint` runs the declared linters.
- Linux dogfood run 27.
