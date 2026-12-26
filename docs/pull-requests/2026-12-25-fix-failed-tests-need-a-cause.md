<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(agent): the implementer looks for a test failure's cause before it writes

**Branch:** `fix/failed-tests-need-a-cause`
**Base:** `main`

## Overview

When verify fails, the implementer's next prompt now tells it to find the cause
of the failed tests before it changes code, and its system prompt excepts that
case from the rules to write first.

## Motivation

In a dogfood run on 2026-12-25 eight tests failed because the new code called a
vector as a function:

```clojure
(concat (pr-lifecycle/hooks-disabled-git-args) args)
```

That throws on every call. The callers caught everything and returned `nil` or
`false`, so the test output showed no error. The implementer has a shell, but it
did not run a failing test. It took another fault for the cause, wrote a fix for
that one and ended its turn. The same eight tests failed again, after 21 minutes
of implement and 11 of verify. The next attempt named the same wrong cause, and
gave the callers messages that say "failed" without the error.

The fault it fixed was real, but hidden behind the first. With the call
corrected, and that fix in place, all six tests of the file pass.

Its system prompt works against looking first: "Your FIRST action must write a
file", and "After at most 3 file reads, you MUST start writing". The section on
failed tests said only that they must be fixed.

## Changes in Detail

| File | Change |
|------|--------|
| `repo-index/messages/en-US.edn` | `:prompt/test-failures-intro` asks for the cause first, and says that this comes before the two write-first rules. |
| `prompts/implementer.edn` | The write-first rules have an exception: a task with a "Test Failures" section. Without it the system prompt would outrank the new text (found by Copilot). |
| `implementer_test.clj` | The prompt for failed tests carries the text ahead of the failures, and the system prompt has the exception. |

The text asks for three things:

1. Name the error and what shows it. A `nil` or `false` result is not a cause.
2. If the output does not show the error, read what the failing call calls, and
   run that one call or test in a shell. The whole suite is left to verify.
3. Make code that drops an error report its class and message, so that the next
   failure names the cause if the fix is wrong.

## Known limits

1. Whether the wording changes what the model does is not measured. The next
   dogfood run that fails verify shows it.
2. The prompt does not say when the same tests failed in the round before. The
   section on earlier denials leaves out what the latest denial repeats.

## Testing Plan

1. `implementer_test` and `implementer_task_sections_test` pass under Babashka.
2. Three breakages fail a new test: the old text, the failures shown ahead of the
   introduction, and the system prompt without its exception.

## Deployment Plan

None. A session that starts after the merge gets the text.

## Related Issues/PRs

1. #3412 changes the same agent's system prompt, in other lines.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added, and each seen to fail on a breakage
