<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(policy-pack): report the column where a content-scan pattern matched

## Overview

`find-matches` reported a match's column by searching the line for the
matched text. That finds the text's first occurrence, which is not
always where the pattern matched. The column now comes from the regex
matcher itself.

## Motivation

A pattern with a word boundary or a lookaround can skip an earlier copy
of the text it matches. For `\bfoo\b` on `foobar foo`, the match starts
at column 8, but the search found `foo` inside `foobar` and reported
column 1. A violation then pointed at the wrong place on the line.

## Changes in Detail

- `detection/matching.clj`: `find-matches` runs `re-matcher` and `.find`
  on each line. `:match` is `.group` and `:column` is `.start` plus one.
  The line, context and one-entry-per-line behaviour are unchanged.
  `any-pattern-matches-multiline?` already read the matcher this way.
- `detection/matching_test.clj` (new): a word boundary, a lookbehind, a
  pattern with groups, and matches on two lines.

## Testing Plan

- `detection.matching-test`, `detection-test`, `ast-test` and
  `builtin-detectors-test`: 27 tests, 131 assertions, 0 failures.
- With `matching.clj` from main, the boundary and lookbehind cases fail.
- Loading the namespace with `*warn-on-reflection*` reports nothing.
- `bb pre-commit` passed.

## Deployment Plan

No migration or configuration change. Columns in content-scan violations
change only where the old search found an earlier copy of the text.

## Checklist

- [x] Column read from the matcher
- [x] New test fails on main, passes here
- [x] `bb pre-commit` passed
