<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(policy-pack): an external PR evaluation reports its violations as findings

## Overview

`evaluate-external-pr` now returns each violation as a finding: the detector's own keys with the rule's `:rule-id`
and `:severity`. Its docstring promised that shape, and every caller reads it. The summary's severity counts now
count those violations.

Base branch: `main`.

## Motivation

`core/check-artifact` returns violations as `{:rule rule :violation violation :timestamp instant}`.
`evaluate-external-pr` passed those maps through unchanged as `:evaluation/violations`. Its docstring said
`{:rule-id kw :severity kw :message str :path str}`, and the callers read those top-level keys:

- The TUI calls `evaluate-external-pr` itself and keeps the result as the PR's `:pr/policy`. Its policy tree labels
  each violation from `:message` or `:rule-id`, colours it by `:severity`, and lists `:artifact-path` and `:matches`.
  With the nested maps every label was empty and every violation had no severity.
- The summary counted `(map :severity all-violations)`. The nested maps have no `:severity`, so every severity count
  was 0. The summary also gained a `nil` key holding the number of violations. The TUI's severity line, built from
  those counts, never showed.
- The operator publishes the evaluation's violations as `:gate/violations`. supervisory-state's
  `normalize-violation` reads `:rule-id`, `:severity` and `:message` from each one. Each recorded violation came out
  as rule `:unknown`, severity `:info` and an empty message. The workbench adapter flags a policy evaluation as
  critical when a violation has severity `:critical`, so it never flagged one.

The compiled check-fn (`compiler.check/detect-rule-violations`) already builds this shape with
`violation-with-rule`. The external evaluation now uses the same function, so the gate and the external evaluation
report violations the same way.

## Changes in Detail

| File | Change |
|------|--------|
| `components/policy-pack/src/ai/miniforge/policy_pack/compiler/check.clj` | `violation-with-rule` is public, with a docstring naming its two callers. |
| `components/policy-pack/src/ai/miniforge/policy_pack/external.clj` | New `findings` turns every `check-artifact` violation into a finding with `check/violation-with-rule`. `:evaluation/violations` holds those findings, and the severity counts read their `:severity`. The docstring describes the shape. |
| `components/policy-pack/test/ai/miniforge/policy_pack/external_test.clj` | New tests: the TODO rule's violation names its rule, severity, message and file; the summary counts it once at the rule's severity; the same PR evaluated twice gives the same evaluation. The rule's id and severity are now constants the tests share. |

- The verdict is unchanged: it still follows each artifact's `:passed?`.
- A violation no longer carries `:timestamp`. The same PR now gives the same evaluation, which
  `work/n09-external-pr-read-only-eval.spec.edn` requires ("Same PR SHA produces same evaluation results").
- The number of violations is unchanged, so callers that count them see the same counts.
- The TUI's recommendation reads `:auto-fixable?` from the violations. No detector that `check-artifact` runs writes
  that key, so this change does not affect it.

## Testing Plan

- All 44 policy-pack test namespaces and `ai.miniforge.governance.e2e-test` pass: 346 tests, 4969 assertions,
  0 failures.
- The new tests are regression tests. With main's `external.clj` and `compiler/check.clj` loaded under them, all
  three fail. The violation has none of the four keys, the two evaluations differ by timestamp, and the `:low`
  count is 0.
- clj-kondo reports no errors or warnings on the changed files. cljfmt and stratum-lint are clean.

## Deployment Plan

None. The change takes effect on the next evaluation.

## Related Issues/PRs

PR #3653 made `:evaluation/passed?` follow `check-artifact`'s `:passed?`. The read-only evaluation spec adds per-rule
results and a report on top of this function; both list these findings.

## Checklist

- [x] The new tests fail without the change and pass with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
