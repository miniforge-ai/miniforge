<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references reads a producer's code, not its docstrings and comments

## Overview

The `:stale-references` gate compared each producer file's whole text
before and after a change. Keywords and def'd names that appeared only in
docstrings, comments or regex literals counted as the producer's contract.

The gate now compares producers on their code. `code-text` blanks string
literals (docstrings and regex literals included), line comments and
character literals, and `check-stale-references` reads producers through
it. The consumer side is unchanged.

## Motivation

Dogfood finding 55, run 14:

- A policy asked for the deletion of a no-op function. Its docstring named
  a shared key, `:execution/worktree-path`.
- The gate read the deleted docstring as removing the key and listed every
  live reader of it. It denied the deletion twice.
- To get past the gate, the agent copied the keys into code: an
  unrequested behavior change.

The same cause hides real removals. A producer that renames a key in code
and leaves a comment naming the old key still contains the token, so the
gate reads it as kept.

## Changes in Detail

1. **`gate/stale_references.clj`.**
   - Layer 0: `prose-pattern` matches a string literal, a line comment, or a
     character literal, as the reader reads each.
     - A line comment ends at a newline or a carriage return.
     - An escape is a backslash and the next character, a line terminator
       included (`(?s)`), since a regex literal may escape a newline.
     - A character literal is matched whole, as the reader's `readToken`
       reads it: up to whitespace (`Character/isWhitespace` or a comma) or
       a terminating macro (`\space`,
       `\u0041`). So `\"` and `\;` open no string or comment, and no part
       of a name such as `pace` is left behind as a token.
     - The quantifiers are possessive, so a long string literal cannot
       overflow the stack.
   - Layer 0: `prose-blank` turns a string literal into `""` and anything
     else into a space. A string type hint such as `^"[B"` still reads as
     metadata, so `def-name-pattern` still finds the def it hints.
   - Layer 1: `code-text` replaces each match with its `prose-blank`.
   - `check-stale-references` binds `before-code` and `after-code` with
     `update-vals` and passes them to `producer-families`,
     `removed-per-file` and the `survives-in` lookup in place of the raw
     text. Consumer search (`referencing-files`, `first-hit`) still reads
     raw files.
   - The namespace and `check-stale-references` docstrings state the
     code-only reading.
2. **Stratum budget: option A, warn mode.** `stale_references.clj` spans
   6 layers on `main` (SL003, max 3). The commit uses
   `MINIFORGE_STRATUM_BUDGET_MODE=warn`, as #2609, #2613 and #2633 did, and
   adds no layer.
   - Option B was to split the namespace first in its own PR. That moves
     about 280–300 lines and needs `MINIFORGE_COMMIT_BUDGET_OVERRIDE`, so it
     trades one override for another and puts a mechanical move ahead of a
     bug fix. The split remains worth doing as its own refactor: this file
     has now taken four warn-mode commits.

Limits:

- A key that a producer writes only inside a string literal (EDN read at
  runtime, for example) is no longer seen as provided.
- Consumers are still matched on raw text. A consumer whose docstring names
  a removed key is still listed.

## Testing Plan

1. **New `stale-references-prose-test`.** `check-producer-change` builds
   each gate fixture.
   - `code-text-blanks-prose-and-keeps-code` covers docstring, comment and
     regex keywords; escaped quotes; `\"` and `\;` character literals;
     named and unicode character literals; a space character literal
     before a key; a character literal before a non-ASCII space; a regex
     literal that escapes a newline, with code before
     the next string; a comment ended by a carriage return; a string type
     hint; and a 200,000-character string literal, with and without
     escapes.
   - `check-passes-when-a-docstring-naming-a-key-is-deleted` reproduces run
     14. It fails on `main`.
   - `check-denies-a-removal-a-comment-still-names` checks that the consumer
     is listed and `:survives-in` is empty. It fails on `main`.
   - `check-denies-removing-a-def-a-character-literal-spells`: removing
     `(defn pace ...)` beside a kept `\space` still lists the caller.
   - `check-denies-removing-a-string-hinted-def`: removing
     `(def ^"[B" ledger-bytes ...)` still lists the reader.
2. **Mutations, each caught by the new tests.**
   - Raw text passed to `producer-families`.
   - Raw text passed to `removed-per-file`.
   - Raw text in the `survives-in` lookup.
   - `prose-pattern` without the character-literal alternative.
   - A two-character character literal (`\.`).
   - A line comment that runs past a carriage return.
   - A string literal blanked to a space.
   - A backtracking `prose-pattern`, which throws `StackOverflowError`.
   - `prose-pattern` without `(?s)`.
   - A character literal that runs through whitespace.
   - A character literal that stops only at ASCII whitespace (`\s`).
3. All gate component tests pass: 285 tests, 1043 assertions.
4. `bb pre-commit` passes with `MINIFORGE_STRATUM_BUDGET_MODE=warn`. Its
   only finding is SL003 on `stale_references.clj`. Commit budgets: 108,
   133, 24 and 15 of 200 lines.

## Review

Copilot's first review found three ways the first version of `code-text`
lost code that the raw text kept. Each is fixed and has a regression test:

- `\space` left `pace`, which hid the removal of a def named `pace`.
- `^"[B"` became `^`, so `def-name-pattern` no longer found the hinted def.
- A comment ended by a bare carriage return ran to the end of the file.

Its second review raised two more:

- A regex literal that escaped a physical newline did not match, so its
  closing quote paired with the next string's opening quote and the code
  between was blanked. Fixed with `(?s)`, with a regression test.
- A space character literal (a backslash and a space) was said to swallow
  the key after it.
  Not changed: the reader reads `[\ :ledger/skipped]` as one token and
  throws `Unsupported character`, and `prose-pattern` reads it the same
  way. A space literal followed by whitespace stops there, which a new
  test pins.

Its third review opened no issue and asked for a closer look at two
reader edge cases:

- Unicode whitespace: the character-literal arm stopped at `\s` (ASCII
  only), where the reader stops at any `Character/isWhitespace`
  character. It now uses `\p{javaWhitespace}`, with a regression test.
- `#!` comments: the reader reads `#!` at the start of a token as a line
  comment, and `prose-pattern` does not. Not changed. In this repository
  `#!` occurs only in shebang lines, which name no key and hold no quote,
  so reading one as code changes nothing. Matching only at a token start
  would need a lookbehind that repeats the token-character class.

## Deployment Plan

Ships with the next build. No configuration or data migration.

## Related Issues/PRs

- Base branch: `main`. No dependencies.
- Earlier fixes to this gate: #2609, #2613, #2633.

## Checklist

- [x] Regression tests reproduce the run-14 denial and the hidden removal
- [x] Mutation check of each changed call site and the pattern
- [x] No new layer in an over-budget file; warn mode disclosed
- [x] Commit and PR budgets checked
