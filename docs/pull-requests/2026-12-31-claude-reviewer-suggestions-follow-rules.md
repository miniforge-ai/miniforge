<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(reviewer): every suggestion follows the rules the review applies

## Overview

The reviewer prompt asks for a suggested fix with every issue. Nothing said
that the suggestion has to follow the rules the review checks. A new
guideline says that every suggestion, at every severity, follows them. When
the plain fix breaks a rule, the reviewer suggests the fix the rule allows.

## Motivation

In a dogfood run on this repository, one review of a privacy projection had
a blocking finding and a warning that disagreed:

- The blocking finding cited rule 005: a function in a non-boundary
  namespace threw `ex-info`, and should return an anomaly.
- The warning, about a resource missing from the classpath, suggested adding
  `(when-not url (throw (ex-info ...)))`.

The implementer applied both. The next policy check denied the new `throw`
under rule 005. That was the task's fifth redirect, so the task failed, and
the task that depended on it never ran.

Earlier runs show the same shape across two gates. A review suggested a
throw, or an anomaly type outside the vocabulary, and the policy check then
denied it. Each costs a round and can end the task.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/reviewer.edn` | A guideline after "Be constructive": every suggestion, at every severity, follows the rules the review applies. A fix that a Policy Rule or another finding forbids, such as a `throw` outside a process boundary, sends the change back. When the plain fix breaks a rule, suggest the fix the rule allows |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | `test-reviewer-prompt-suggestions-follow-the-rules` matches the whole guideline in the loaded reviewer prompt, up to the next guideline |
| `docs/pull-requests/2026-12-31-claude-reviewer-suggestions-follow-rules.md` | This doc |

The guideline changes no verdict and no severity. It applies only to the
`:suggestion` text of an issue.

## Testing Plan

- [x] `ai.miniforge.agent.prompts-test`: 0 failures.
- [x] The new test with main's `reviewer.edn`: 1 failure, as the guideline
  is not there.
- [x] clj-kondo, cljfmt and `bb lint:stratum-files` on the changed test
  file: no findings.

## Deployment Plan

None.

## Related Issues/PRs

The rule-005 boundary list is in
`standards/miniforge/foundations/exceptions-as-data.mdc`.

## Checklist

- [x] Tests ship with the change
- [x] No new layer in a changed file
