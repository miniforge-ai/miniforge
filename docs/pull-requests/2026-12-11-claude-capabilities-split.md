<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(gate): split `capabilities.clj`; its `:lint` docs name the declared linters

## Overview

`gate/capabilities.clj` registers the mechanical checks (`:lint`, `:format`,
`:syntax`, `:no-secrets`) as policy-pack capabilities. It had 7 layers, so
stratum-lint's SL003 refused any edit to it. That left two stale statements
in place after #2793 and #2797:

- `check-lint`'s docstring and the namespace docstring called `:lint` "the
  clj-kondo lint gate", and the capability's metadata said `:tool :clj-kondo`.
  Since #2793, `:lint` runs the linters the repository declares in
  `.miniforge/config.edn`.
- The namespace docstring said gate depends on policy-pack "transitively via
  connector-linter". #2797 removed that dependency; the direct one remains.

This PR moves the checks into three namespaces of at most three layers and
fixes both statements. It finishes the brief's third "done when":
`gate/capabilities.clj` and the docstrings match the behaviour.

## Changes in Detail

1. **`gate/capabilities/violation.clj`** (new): `gate-failed?`,
   `gate-result->violation` and `run-gate-capability`, moved unchanged.
   `run-gate-capability` becomes public, because `gates` calls it from
   another namespace.
2. **`gate/capabilities/format.clj`** (new): the pure format-drift check
   (`check-format` and its helpers), moved unchanged.
3. **`gate/capabilities/gates.clj`** (new): `check-lint`, `check-syntax` and
   `check-no-secrets`, moved unchanged except `check-lint`'s docstring, which
   now names the declared linters.
4. **`gate/capabilities.clj`** keeps `mechanical-capabilities`,
   `register-mechanical-capabilities!` and the `ensure-registered` defonce,
   in three layers. It points at the moved checks. The `:lint` entry's
   `:meta :tool` changes from `:clj-kondo` to `:declared-linters`. The
   namespace docstring is shortened and drops the connector-linter path.

## Behaviour changes

- **`(get-in (policy-pack/get-capability :lint) [:meta :tool])`** is now
  `:declared-linters`. Nothing in the repository reads a capability's
  `:tool`; it is descriptive metadata.
- **Public vars leave `ai.miniforge.gate.capabilities`**: `gate-failed?`,
  `gate-result->violation`, `check-format`, `check-lint`, `check-syntax` and
  `check-no-secrets`. No code outside the moved namespaces referred to them.
  `capabilities_test` uses only `register-mechanical-capabilities!` and the
  registry.
- Check behaviour is unchanged. Each moved function was compared with its
  original on main.

## Testing Plan

- **`capabilities_test`**: the new `lint-capability-runs-the-declared-linters-test`
  pins `:tool :declared-linters`. It also runs a policy rule's per-file
  artifact through the registered `:lint` capability against a repo that
  declares a stand-in linter. The violation names `:lint`, the file and the
  linter.
- **Runs**:
  - Every gate component test namespace plus `policy-pack.detection-test`:
    346 tests pass under a UTF-8 locale.
  - `bb pre-commit` passes on each commit, including stratum-lint on the new
    namespaces. `bb pr-budget`: 295 / 600 before this doc.

## Deployment Plan

Merges to main. No migration.

## Related

- #2793: `:lint` runs the declared linters.
- #2797: verify runs `:lint`; gate drops connector-linter.
