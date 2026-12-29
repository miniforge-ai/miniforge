<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(policy-pack): an external PR evaluation fails on require-approval rules

## Overview

`evaluate-external-pr` now passes a PR only when every artifact passes `core/check-artifact`. A violation of a rule
whose action is `:require-approval` fails the evaluation, as a `:hard-halt` violation already did.

Base branch: `main`.

## Motivation

`check-artifact` and `evaluate-external-pr` disagreed about require-approval. `check-artifact` fails an artifact with a
hard-halt, require-approval or unknown-action violation, or a rule scope that does not compile. `evaluate-external-pr`
ignored its `:passed?`. It failed the PR only when some artifact had `:blocking` violations, and `:blocking` holds no
require-approval violation. A PR whose only violations needed approval came back with `:evaluation/passed? true`.

The `:ariadne-adoption` theme in `work/themes.edn` lists this completion criterion: ":require-approval denies with an
approval obligation instead of passing as a warning". The external PR evaluation did not meet it.

## Changes in Detail

| File | Change |
|------|--------|
| `components/policy-pack/src/ai/miniforge/policy_pack/external.clj` | `:evaluation/passed?` is `(every? :passed? results)` over the `check-artifact` results. |
| `components/policy-pack/src/ai/miniforge/policy_pack/interface.clj` | The docstring callers read for `evaluate-external-pr` says what fails the evaluation. |
| `components/policy-pack/test/ai/miniforge/policy_pack/external_test.clj` | New test: a PR that adds a TODO fails against a require-approval rule and a hard-halt rule, and passes against a warn rule. The read-only and summary tests built the same pack and diff; all three now share one helper and its constants. |

- A PR with no artifacts still passes, as before.
- Unknown-action violations and a scope that does not compile were already in `:blocking`, so their verdict is
  unchanged. Only require-approval violations change it.
- The operator records the verdict. For a PR with only require-approval violations, it now publishes `:gate/failed`
  instead of `:gate/passed`, and the PolicyEvaluation it records has `:policy-eval/passed?` false.
- In the TUI, that PR's policy badge and policy filter now read "fail". Its recommendation does not change: the TUI
  already picks it from the violations before it reads the verdict.
- The TUI and CLI tests pass in a stub evaluation. The governance end-to-end test in `projects/miniforge` calls the
  real function. It asserts that a prompt-injection diff does not pass and compares violation counts, so a stricter
  verdict leaves it true.

## Testing Plan

- `external-test`, `standard-packs-test`, `detection-test`, `interface-test` and `scope-refusal-test` pass: 52 tests,
  619 assertions, 0 failures.
- The new test is a regression test for changed behaviour. With main's `external.clj` loaded under it, the
  require-approval case fails and the hard-halt and warn cases pass.
- `ai.miniforge.governance.e2e-test` passes with `projects/miniforge/test` on the classpath: 4 tests, 105 assertions,
  0 failures.
- clj-kondo reports no errors or warnings on the changed files. cljfmt and stratum-lint are clean.
- The pre-commit hook passed for the commit.

## Deployment Plan

None. The change takes effect on the next evaluation.

## Related Issues/PRs

The read-only evaluation spec, `work/n09-external-pr-read-only-eval.spec.edn`, builds per-rule results on this
function. A per-rule result that fails a require-approval rule needs the overall verdict to fail it too.

## Checklist

- [x] The new test fails without the change and passes with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
