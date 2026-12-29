<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the reviewer blocks a second copy of a decision the code already makes

## Overview

The reviewer prompt gains one item under "Recurring miniforge defects": a second copy of a decision. When the change
decides something a repository function already decides, the reviewer finds that function with `context_grep`. It
traces the change's answer back to that function's own answer. A call is not enough, since the code can read another
field of the result or work the answer out again. A copy that can give a different answer is a blocking issue. The
issue names an input on which the two differ. The fix uses the function's own answer or derives both from one place.

Base branch: `main`.

## Motivation

A dogfood run of the external PR evaluation spec passed every gate on main. Both tasks, the run-level verify and the
run-level review all approved. The run gave `evaluate-external-pr` a per-rule result and added a markdown report and
a `pr evaluate` CLI command.

- The overall verdict, `:evaluation/passed?`, comes from `core/check-artifact`'s `:blocking` list. That list holds
  `:hard-halt` violations and violations `detection/classify-violations` cannot classify.
- `check-artifact` also returns its own answer, `:passed?`, which fails on `:require-approval` violations too. So on
  main the overall verdict already departs from `check-artifact`: a lone `:require-approval` violation fails
  `:passed?` and leaves `:blocking` empty, and the evaluation passes. `evaluate-external-pr` calls `check-artifact`,
  so a rule that only asked for the call would not catch this.
- The new per-rule result did not call `classify-violations`. It used its own set, `#{:hard-halt :require-approval}`,
  to mark a rule `:fail`, and marked every other violated rule `:warn`.
- The two disagree on two inputs. A rule with a `:require-approval` violation is `:fail` while the overall verdict
  passes. The report then reads "Result: Passed" above a FAIL row, and the command exits 0. A rule whose action is off
  the vocabulary is `:warn` while the overall verdict fails. The first `:fail` agrees with `check-artifact`'s own
  `:passed?`; the second `:warn` agrees with none of them.
- A probe against the run's output confirmed both cases. The run's own tests passed: 33 tests, 500 assertions.

Each review had the code-quality rule's DRY section in context and did not flag the copy. That section is about
helpers copied between namespaces, and this copy was written fresh, not pasted. The new item asks the reviewer to look
for the existing decision whether or not the code was copied. It also asks the reviewer to follow the answer past
the call.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/reviewer.edn` | New item "A second copy of a decision" after "A read with no writer". |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | `second-copy-of-a-decision-blocks` matches the whole new item, from its trigger to its fix, and requires the item to end there. `test-reviewer-prompt-blocks-a-second-copy-of-a-decision` checks it in the reviewer prompt. |

- The item names a hardcoded set of blocking actions as its example, because that was the copy in the dogfood run.
- The item is only in the reviewer prompt. The implementer and planner prompts are unchanged.
- `:prompt/version` is unchanged, as in #3604, #3631 and #3633.

## Testing Plan

- `prompts-test` passes: 15 tests, 57 assertions, 0 failures.
- Against main's reviewer prompt, the new check fails. A Python regex check with the same pattern found no match.
- The pattern rejects four weakened texts. Two are "`:blocking` only if a test fails" and "A call to the function is
  enough". The others are a trigger that names only pasted code and an example without the hardcoded set.
- The pattern also rejects text added to the item after its fix. That covers a sentence on the same line or the
  next, a nested bullet, and an indented paragraph after a blank line. It still matches when a new item follows
  this one, or when the item ends the prompt.
- The pre-commit hook passed for the commit.

## Deployment Plan

None. The prompts load from resources on the next run.

## Related Issues/PRs

- #3604 added the "A read with no writer" item that this item follows. Its PR doc is
  `docs/pull-requests/2026-12-27-claude-reads-need-a-writer.md`.
- The dogfood run's output is not landed. Its per-rule result needs to agree with the overall verdict first.
  PR #3653 makes `:evaluation/passed?` follow `check-artifact`'s `:passed?`, so a `:require-approval` violation fails
  the evaluation.
- The review retry that runs when a rejection lists no blockers has no `context_grep`, so it cannot apply this item.
  PR #3649 fixes that.

## Checklist

- [x] The new check fails without the change and passes with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
