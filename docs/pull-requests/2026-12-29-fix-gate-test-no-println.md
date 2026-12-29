<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(gate): the gate tests no longer print when they leave rows out

## Overview

Four gate tests printed a line from their bodies when they left rows out on the system they ran on. They no longer
print. Each says in its `:doc` which rows run where, and what it asserts elsewhere, and so does
`git-fixtures/undecodable-names?`. Which rows run, and what they assert, is unchanged.

## Motivation

`testing/standards.mdc` forbids `println` in test bodies.

## Changes in Detail

1. `gate.lint.path-check-test/test-a-linter-is-given-no-path-text-cannot-name` and
   `gate.format-test/test-a-formatter-is-given-no-path-text-cannot-name`: the `when-not` form that printed a SKIP line
   where the file system refuses a name that is not UTF-8 is removed. The `:doc` says the rows of a changed
   `src/<0xff>.clj` run only where `undecodable-names?` holds, and that elsewhere the test asserts only that the
   unchanged `src/<U+FFFD>.clj` is not rewritten.
2. `git-fixtures/undecodable-names?`: its docstring says the same.
3. `gate.git-change-integration-test`: `test-a-file-read-tells-an-answer-from-a-lookup-that-fails` and
   `test-a-producer-whose-lookup-fails-denies-as-unfinished` printed a SKIPPED line where the process can search a
   directory with mode `---------`, as root can. Each `if` that printed it is now a `when-not`, and the `:doc` says
   which rows run only where the process cannot search such a directory.

## Testing Plan

1. A search of the gate component and project tests finds no other `println` in a test body; the remaining
   `println` and `prn` are text the tests give a checker.
2. Under babashka, on macOS: `path-check-test`, `format-test` and `git-change-integration-test`, 31 tests, 144
   assertions, 0 failures, 0 errors, and nothing printed by a test.
3. No mutant: no assertion changes, and each guard is the same as before.

## Size

42 reportable lines from main (bd2bb05988), under the 600-line budget, all test, in one commit.

## Deployment Plan

No migration. Tests only.

## Related Issues/PRs

Follows #3686 (`fix/gate-left-out-paths`) and #3619 (`fix/gate-git-failed-reads`), both merged, which added these
lines.

## Checklist

- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
