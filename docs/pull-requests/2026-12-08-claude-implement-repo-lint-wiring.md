<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(implement): gate implement attempts on the repository's declared linters

## Layer

Integration and wiring. Third of three stacked PRs for dogfood finding 56.
It depends on the `:repo-lint` gate (miniforge-ai/miniforge#2700) and
`subprocess/run-bounded` (miniforge-ai/miniforge#2687), both merged.

## Overview

Runs the `:repo-lint` gate on every implement attempt. When a repository
declares a linter and an attempt fails it, the attempt is denied before
verify. The linter's own output then becomes the repair instruction in the
implementer's next prompt. The PR also adds the work spec for the remaining
step: this repository's own stratum-lint declaration.

## Motivation

Dogfood finding 56: in run 15, a 4-layer `privacy_filter.clj` (SL003)
passed the implement gates and four verify rounds. The reviewer flagged it,
which cost redirect 4 of 5. Task commits skip the pre-commit hook on
purpose, and no gate ran stratum-lint.

## Changes in Detail

1. `phase/defaults.edn` (phase-software-factory): implement gates are now
   `[:syntax :format :lint :repo-lint :no-secrets :codex-consultation
   :stale-references]`. Workflows that use the implement default, such as
   quick-fix, get the gate.
2. `canonical-sdlc-v2.0.0.edn`: its implement override is now `[:syntax
   :lint :repo-lint :no-secrets]`. A workflow's `:gates` replaces the
   default's mechanical gates, and `merge-gates` re-adds only
   `policy-gates`. `:repo-lint` is a mechanical gate, like `:lint`, so the
   workflow that dogfood runs names it explicitly. `policy-gates` stays for
   governance gates, so `phase/registry.clj` is untouched. That file already
   has 5 layers on main.
3. `repo-index` messages: the implementer prompt labelled every gate error's
   `:files` as "files still referencing it:", which is stale-references
   wording. A `:repo-lint` denial would have read "files still referencing
   it: src/privacy_filter.clj". The label is now "files to fix:", which fits
   both gates. Only those two gates set `:files`.
4. `work/repo-lint-stratum-declaration.spec.edn` (theme
   `:policy-enforcement`, tier `:high`) and `work/QUEUE.md`: the remaining
   step. The repository commits `.miniforge/config.edn` (with a `.gitignore`
   exception) and declares a `bb lint:stratum-files` task. That task runs
   stratum-lint `--fix` and then the plain check over its arguments. The
   spec also records that finding 56 option 3 (reviewer input) is deferred.

## Testing Plan

- `projects/miniforge/test/.../phase_software_factory/repo_lint_redirect_integration_test.clj`
  is the acceptance test for the finding. It runs in the project's
  integration suite (`bb test:integration`), as `frameworks/polylith`
  (dewey 310) requires: it drives git in a temporary repository and takes
  over 100 ms. The test sets up a real temporary git repository
  whose base declares a stratum-lint stand-in. The attempt adds
  `src/privacy_filter.clj`. Then:
  - `gate/check-gates [:repo-lint]` denies the attempt.
  - The result is projected onto `:phase/gate-failures`, exactly as
    `execution-transition/apply-gate-validation` does.
  - `implement/build-implement-task` and `agent/implementer-task->text`
    render a prompt with `[repo-lint]`, the SL003 line, and the
    structured `files to fix: src/privacy_filter.clj` line. The SL003
    line names the path too, so the test matches the whole `:files`
    line; it fails when the renderer drops `:files`.
- The denial lands in implement, before verify, because both gate lists
  name `:repo-lint`: `repo_lint_wiring_test.clj` (workflow) checks
  canonical-sdlc's implement phase, and `implement_test.clj` pins the
  phase default in its two gate vectors. The acceptance test does not ask
  `phase/phase-defaults` again: its first call loads every phase
  implementation, about 11 s.
- Workflow, phase, phase-software-factory, and agent prompt suites.

## Deployment Plan

The change takes effect on merge for every implement phase. A repository
with no `.miniforge/config.edn` at its base commit, or one that reads as
one EDN map without `:repo-lint/linters`, is unaffected: the gate passes
silently. A config that is there but malformed (not EDN, more than one
form, or a form that is not a map) denies every implement attempt with
`:repo-lint-declaration`, declared linters or not. The gate reads the
config at the base commit, so no attempt's edits can clear that denial:
the config needs repair on the base branch. This repository ignores
`.miniforge/` and declares nothing until the spec above lands, so its
dogfood runs see no change yet.

Rollout risk for a repository that declares linters and runs governed:
the gate's `:timeout-ms` and output bounds hold on the host, but on the
Kubernetes executor `exec-in-pod` ignores its options, so a linter has no
deadline and its output arrives uncapped (the gate cuts it only for the
prompt). On the OCI CLI executors the deadline stops the host CLI, while
the command inside the container runs on until the container is released.
The acceptance test runs on the host only. miniforge-ai/miniforge#2713
tracks both gaps; until it lands, a governed repository on those
executors should declare only linters that terminate on their own and do
not write to the checkout.

Only canonical-sdlc gives implement `:on-fail :implement`, so a denial
there re-enters implement with the linter output in its prompt.
quick-fix, simple, and simple-v2 take the phase-default gates with no
`:on-fail`: `leave-implement` marks a gate-denied attempt `:failed`
whatever its `:iterations` budget, and with no redirect branch the run
fails. That already holds for `:lint` and `:syntax`; this PR adds
`:repo-lint` as one more such denial for a repository that declares
linters. Giving those workflows a repair loop changes their routing for
every gate, so it is left to its own change.

## Related Issues/PRs

- Dogfood finding 56.
- Depends on miniforge-ai/miniforge#2687 (`subprocess/run-bounded`) and
  miniforge-ai/miniforge#2700 (the `:repo-lint` gate), both merged.
- miniforge-ai/miniforge#2713 tracks the executor adapters' `:timeout-ms`
  gaps that #2700 documents as a known limit.

## Checklist

- [x] Tests with code
- [x] Layer budget (stratum-lint clean on changed Clojure files)
- [x] Work spec follows dewey 021, and `bb work:queue` was regenerated
- [x] Under commit and PR budgets
