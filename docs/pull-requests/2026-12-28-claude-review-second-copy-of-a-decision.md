<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the reviewer blocks a second copy of a decision the code already makes

## Overview

The reviewer prompt gains one item under "Recurring miniforge defects": a second copy of a decision. When the change
decides something a repository function already decides, the reviewer finds that function with `context_grep` and
checks that the new code calls it. A copy that can give a different answer is a blocking issue. The issue names an
input on which the two differ, and the fix calls the existing function or derives both answers from one place.

Base branch: `main`.

## Motivation

A dogfood run of the external PR evaluation spec passed every gate on main. Both tasks, the run-level verify and the
run-level review all approved. The run gave `evaluate-external-pr` a per-rule result and added a markdown report and
a `pr evaluate` CLI command.

- The overall verdict, `:evaluation/passed?`, comes from `core/check-artifact`'s `:blocking` list. That list holds
  `:hard-halt` violations and violations `detection/classify-violations` cannot classify.
- The new per-rule result did not call `classify-violations`. It used its own set, `#{:hard-halt :require-approval}`,
  to mark a rule `:fail`, and marked every other violated rule `:warn`.
- The two disagree on two inputs. A rule with a `:require-approval` violation is `:fail` while the overall verdict
  passes. The report then reads "Result: Passed" above a FAIL row, and the command exits 0. A rule whose action is off
  the vocabulary is `:warn` while the overall verdict fails.
- A probe against the run's output confirmed both cases. The run's own tests passed: 33 tests, 500 assertions.

Each review had the code-quality rule's DRY section in context and did not flag the copy. That section is about
helpers copied between namespaces, and this copy was written fresh, not pasted. The new item asks the reviewer to look
for the existing decision whether or not the code was copied.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/reviewer.edn` | New item "A second copy of a decision" after "A read with no writer". |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | `second-copy-of-a-decision-blocks` matches the new item's search, blocking and fix sentences. `test-reviewer-prompt-blocks-a-second-copy-of-a-decision` checks it in the reviewer prompt. |

- The item names a hardcoded set of blocking actions as its example, because that was the copy in the dogfood run.
- The item is only in the reviewer prompt. The implementer and planner prompts are unchanged.
- `:prompt/version` is unchanged, as in #3604, #3631 and #3633.

## Testing Plan

- `prompts-test` passes: 15 tests, 57 assertions, 0 failures.
- Against main's reviewer prompt, the new check fails. A Python regex check with the same pattern found no match.
- The pre-commit hook passed for the commit.

## Deployment Plan

None. The prompts load from resources on the next run.

## Related Issues/PRs

- #3604 added the "A read with no writer" item that this item follows. Its PR doc is
  `docs/pull-requests/2026-12-27-claude-reads-need-a-writer.md`.
- The dogfood run's output is not landed. Its per-rule result needs to agree with the overall verdict first, and
  whether `:require-approval` should fail an external PR evaluation is a separate decision.

## Checklist

- [x] The new check fails without the change and passes with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
