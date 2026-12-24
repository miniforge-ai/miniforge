<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(compliance-scanner): write a file back when its patch write fails

## Overview

`execute!` writes each patched file with `symlink/write-in-repo!`, which opens the file with
`TRUNCATE_EXISTING` and then writes the new text. A write that fails part way, as on a full disk (ENOSPC)
or an I/O error (EIO), leaves the file empty or cut short. `patch-tasks!` put that file's anomaly in
`:refused` and went on, though it held the text it had read before the patch. The file kept its cut text,
the rule's other files were committed, and the run went on. The next rule's checkout of `origin/main`
carried the cut file along as a local change, and the file was still cut after the run.

Now `patch-tasks!` writes the file's earlier text back when its patch fails with an `:io-error` after the
read. A file not written back adds the `rollback-refusal` on which `execute!` stops, as a file
`restore-patched!` does not restore already does.

## Motivation

Found in a review of #2998. The code is on `main`: #2998 restores files after a refused PR doc or commit,
but not a file whose own patch write fails.

## Layer

Domain: the `compliance-scanner` component only. Base branch: `main`.

## Changes in Detail

1. `execute.clj`, `patch-tasks!`: when the file was read (`before` is text) and `patch/patch-file!`
   returns an anomaly with `:reason :io-error`, `before` is written back with `symlink/write-in-repo!`.
   The anomaly of a write-back that fails goes in a new `:unrestored` key of the result. A link refusal
   (`:symlink`) is not written back: `write-in-repo!` refuses before it opens the file, or the no-follow
   open fails before it truncates, so nothing was written.
2. `execute.clj`, `fix-and-pr-for-rule!`: `unrestored` starts from `patch-tasks!`'s `:unrestored`, so a
   file not written back joins `:files-refused` and adds the `rollback-refusal`. Both docstrings name the
   write-back.
3. Messages: `:execute/rollback-failed` no longer names a refused PR doc as the cause, since a failed
   patch write now gives it too (Copilot's review of ff8c6d37f).

## Behavior Changes

1. A file whose patch write fails gets its earlier text back. Its rule goes on with its other files, as
   before.
2. A file whose patch write fails and that cannot be written back ends the run with `:rollback-failed`
   after its rule. Before, the run went on.

## Known Limits

1. The write-back also runs when `patch-file!`'s own read fails with an `:io-error` after `patch-tasks!`'s
   read worked. It then writes the same text back.
2. A rule with a file not written back still commits and opens its PR for its other files, which do not
   include that file. The run stops after that rule.
3. On `main`, the read before the patch replaces bytes that are not UTF-8, so such a file is written back
   with them replaced. #2998 makes that read exact.

## Testing Plan

1. `pr_doc_refusal_test.clj`, `a-patch-write-that-fails-part-way-is-undone-test`, with
   `symlink/write-in-repo!` stubbed to empty `regular.clj` and return an `:io-error` (`write-cut-short!`):
   1. The patch write fails: `regular.clj` gets its text back, the refusal is one `:io-error`, and the
      later rule's file is fixed.
   2. The write-back fails too: the refusals are both `:io-error`s and `:rollback-failed`, and the later
      rule is not run.
   On `main` before this change, the first case left `regular.clj` empty.
2. `pr_doc_refusal_test.clj`, `a-patch-that-wrote-nothing-is-not-written-back-test`: a patch refused as a
   link, and a file that could not be read, are refused with no write to undo them.
3. `execute_test.clj`, `skipped-patches-are-not-counted-as-fixed-test`: `patch-tasks!`'s result now holds
   `:unrestored []`.

### Results

All `compliance-scanner` and `workflow-compliance-scanner` test namespaces, plus the cli's `scan-test`
and `scan-execute-test`, and the semantic analyzer's `judge-test`: 213 tests, 933 assertions, 0 failures, 0 errors.

### Mutants

Each mutant was applied in memory and `pr-doc-refusal-test`, `execute-test` and `symlink-test` were run (baseline: 31
tests, 138 assertions, all passing). Each was killed:

1. T1, a failed patch write is not undone: 3 failures.
2. T2, a file not written back is not recorded: 2 failures.
3. T3, a file not written back does not end the run: 2 failures.
4. T4, a file whose read was refused is written back: 2 failures.
5. T5, a patch refused as a link is written back: 1 failure.

## Deployment Plan

None.

## Related Issues/PRs

1. #2998: found in its review. Both PRs change `patch-tasks!` and `fix-and-pr-for-rule!`; the second to
   merge takes a merge of `main`.

## Checklist

- [x] A failed patch write gets the file's text back
- [x] A file not written back ends the run
- [x] One mutant per change, each killed
