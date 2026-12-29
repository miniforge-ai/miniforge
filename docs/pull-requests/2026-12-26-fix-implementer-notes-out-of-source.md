<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(agent): the implementer keeps design notes out of the source

**Branch:** `fix/implementer-notes-out-of-source`
**Base:** `main`

## Overview

The implementer's prompt now says that a design recap a rule asks for, such as a
"simple vs easy" comparison, stays out of comments and docstrings. Comments a rule
requires beside the code, reasons and invariants the code does not show, and what
a caller must know or do stay in the source.

## Motivation

The implementer gets the project's rules as a list, and its prompt calls each one
a constraint "the code you write MUST honor". The `simple-made-easy` rule says to
include a "simple vs easy" comparison and to say where state is kept "when
proposing a design". In the #3059 dogfood run, two of the three tasks wrote both
into a namespace docstring, with a list of the file's layers. In #3458 they take
up 12 of the docstring's 18 lines, blank lines aside. Such lines count toward the
commit limit, go stale with the code, and go against `self-documenting-code`,
which has a docstring state the contract. Miniforge's reviewer let #3458's
through.

## Changes in Detail

| File | Change |
|------|--------|
| `agent/resources/prompts/implementer.edn` | One paragraph in Standards Enforcement. |
| `prompts_test.clj` | A test for it. |

The paragraph does not say where else to put the recap. Nothing reads one from the
implementer, and the prompt for a retry that only submits files asks for no
narration.

The rule itself stays as it is. Its advice fits a planner, which does propose a
design.

## Known limits

The test checks the prompt's text, not what a model does with it. The next dogfood
runs will show that.

## Testing Plan

1. `prompts_test` passes under Babashka, and its new test fails without the new
   paragraph.
2. CI runs the agent tests on the JVM.

## Deployment Plan

None. A run uses the new prompt once the checkout or installed build it starts from
has this change. A process that has already loaded the old prompt keeps it.

## Related Issues/PRs

1. #3458 is the PR with the notes in its docstring. Its review removes them.
2. #2767 added the paragraph on exemptions that this one follows.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Test added, and seen to fail without the change
