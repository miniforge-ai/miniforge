<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(policy-pack): an external PR evaluation reports a result for each rule

## Overview

`evaluate-external-pr` now returns `:evaluation/results`, one entry per rule that ran, and one for a refused rule:
`{:rule/id kw :result (:pass|:fail|:warn) :violations [finding ...]}`. The summary also counts those results as
`:pass`, `:fail` and `:warn`. Each result comes from `check-artifact`'s own classification, so the PR passes exactly
when no rule fails.

Base branch: `main`.

## Motivation

`work/n09-external-pr-read-only-eval.spec.edn` asks for an evaluation report "with per-rule pass/fail and violation
details": `:evaluation/results [{:rule/id, :result, :violations}]` and `:evaluation/summary {:pass N, :fail N,
:warn N}`. Its acceptance criteria include "Evaluation report includes per-rule results". The evaluation returned only
the violations and a verdict for the whole PR.

`check-artifact` already decides which rules apply to a file and how each violation counts. It sorts each violation
by its rule's enforcement into `:blocking` (hard-halt, or an action or severity it does not know),
`:require-approval`, `:warnings` and `:audits`. When a rule's glob does not compile, it refuses the first such rule.
It then runs no rule, and puts one `:policy-pack/invalid-glob` entry naming that rule in `:blocking`. A per-rule result
built from anything else would be a second copy of that decision, and the two could disagree. So each result reads
those lists:

- `:fail`: one of the rule's violations is in `:blocking` or `:require-approval` for some file, or the rule was
  refused.
- `:warn`: otherwise, one of its violations is in `:warnings` or `:audits`. The policy gate also reports audits as
  warnings.
- `:pass`: the rule ran and found nothing.

`check-artifact`'s `:passed?` is false exactly when `:blocking` or `:require-approval` is non-empty. Each entry there
makes a rule fail, so the PR fails exactly when some rule fails.

The rule set is the rules that ran: `check-artifact` returns those as the new `:rules-checked`, in the order it ran
them. A rule whose globs leave out every changed file did not run, so it has no result. A refused rule never ran
either, but it fails the PR, so it has a `:fail` result. Its entry names the rule in `:data`. A second rule with a
bad glob gets no result until the first is fixed, since `check-artifact` names only one.

## Changes in Detail

| File | Change |
|------|--------|
| `components/policy-pack/src/ai/miniforge/policy_pack/core.clj` | `check-artifact` returns `:rules-checked`, the ids of the rules that applied and ran. The docstring now lists the keys it returns; it had named `:errors`, which it does not return. |
| `components/policy-pack/src/ai/miniforge/policy_pack/external.clj` | `evaluate-external-pr` returns `:evaluation/results` and counts them in the summary. Its `findings` helper and the severity counting move to `external/results.clj`. |
| `components/policy-pack/src/ai/miniforge/policy_pack/external/results.clj` | New namespace. `rule-results` builds one result per rule from each check's lists. `findings` and each result's `:violations` use the same `finding`. `summary` counts findings by severity and results by outcome, each count present even at zero. Rule 210 allows three layers in a file, and this code in `external.clj` made four. |
| `components/policy-pack/src/ai/miniforge/policy_pack/interface.clj`, `interface/checking.clj` | The `check-artifact` docstring names `:rules-checked`. It also says `:passed?` is true when `:blocking` and `:require-approval` are empty; it had said "no hard-halt blocking violations", which a require-approval violation also breaks. |
| `components/policy-pack/src/ai/miniforge/policy_pack/interface/builders.clj` | The `evaluate-external-pr` docstring names `:evaluation/results` and the three counts. |
| `components/policy-pack/test/ai/miniforge/policy_pack/external_test.clj` | New tests for each result, including a rule that did not run and a refused rule. Another test checks the counts and verdict for five cases. `todo-pr-evaluation` takes a scope and a diff. |

- `:evaluation/summary` keeps its severity counts and `:total`, which still count violations. The TUI reads only
  those keys.
- `:evaluation/violations` and the verdict are unchanged.
- Adding `:rules-checked` to `check-artifact`'s result changes no caller: the gates and the deployment check read
  named keys from it.
- The new `:evaluation/results` key changes no caller either. The operator's `valid-evaluation?` checks only the
  verdict and the violation and pack lists, and supervisory-state's PolicyEvaluation schema is open.

## Testing Plan

- All 44 policy-pack test namespaces pass, with `ai.miniforge.governance.e2e-test` and the three `check-artifact`
  callers' tests (`gate.policy-test`, `gate.behavioral-test`, `phase-deployment.policy-test`): 385 tests, 5086
  assertions, 0 failures.
- The new tests are regression tests. With main's `external.clj` and `core.clj` loaded under them, 10 assertions
  fail: every per-rule result and every count. The verdict assertions pass on main too, since this change keeps the
  verdict.
- clj-kondo reports no errors or warnings on the changed files. cljfmt and stratum-lint are clean.

## Deployment Plan

None. The change takes effect on the next evaluation.

## Related Issues/PRs

PR #3659 made each violation a finding, and each result's `:violations` holds those findings. PR #3653 made the
verdict follow `check-artifact`'s `:passed?`. The spec's report rendering and `miniforge pr evaluate` come in later
PRs and read these results.

## Checklist

- [x] The new tests fail without the change and pass with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
