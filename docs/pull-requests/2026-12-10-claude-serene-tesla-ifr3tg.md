<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references reads a producer without its rich comments and discarded forms

## Overview

The :stale-references gate compares a producer's code before and after a
change. It read `(comment ...)` rich-comment forms and `#_` discarded forms
as code, so deleting an example from a rich comment was denied as removing
the keys and def'd names the example named. The gate now reads each
producer, before and after, with those forms blanked. The consumer-side
search is unchanged.

## Motivation

Linux dogfood run, 2026-12-06, spec phase-transition-graph-validator. The
implementer deleted example lines inside the rich comment at the end of
`components/phase/src/ai/miniforge/phase/interface.clj`. The keys in them
appeared nowhere else in that file. The gate denied the change for
`:workflow/id`, `:no-secrets` and `:test`, and the task lost one of its five
redirects to the false denial.

There were two paths to the denial:

- `produced/tokens` reads the raw before-content with edamame, which reads a
  `(comment ...)` form as a list. A map literal or `def` value inside it is
  written data, so its keys count as produced.
- `code-text` blanked only prose, so a def'd name inside a rich comment
  (`(def workflow ...)`) was a candidate token, and a key that survived only
  in a rich comment or a `#_` form counted as still present.

`#_` forms reach only the second path: edamame already discards them.

This is the follow-up to the prose fix
([miniforge-ai/miniforge#2680](https://github.com/miniforge-ai/miniforge/pull/2680)),
which added `code-text`. This PR extends `code-text`.

## Changes in Detail

1. `stale-references.lexical` (new, 2 strata). It holds `prose-pattern`,
   moved verbatim from `stale-references`, and `masked-text`, which
   replaces each prose match with text of the same length: spaces for a
   line comment, `x`s inside a string's quotes, `x`s for a character
   literal. Every delimiter left is code, and offsets agree with the
   original. `form-end` bounds the form that starts at an index in the
   masked text by balanced delimiters. The `form-heads` table drives it:
   `#_` and `^` take two forms, reader-macro prefixes and tagged-literal
   tags take one, an opening delimiter takes a collection, and a token or
   string is whole.
2. `stale-references.unevaluated` (new, 3 strata). `unevaluated-spans`
   finds each outermost `(comment ...)` / `(clojure.core/comment ...)` list
   and each `#_` at a reader boundary, then bounds it with `form-end`.
   `evaluated-text` blanks those spans in the original text, in one pass
   (`blank-spans`). It keeps line breaks and length, so a blanked text is
   still readable Clojure.
3. `stale-references`: `code-text` blanks the unevaluated forms, then the
   prose. `removed-tokens` passes each before- and after-content through
   `evaluated-text` before `produced/tokens`, `produced/names` and
   `code-text` read it. `removed-per-file`, `producer-families` and the
   `survives-in` check reach both changes through `code-text` and
   `removed-tokens`. `stale-references.check` is unchanged.

Not blanked, by design: a quoted `'(comment ...)` (data), a list headed by
another symbol (`comment-out`), and a `(comment` or `#_` directly after a
prefix such as `#` or `'`. Blanking `#(comment ...)` would leave a bare `#`
that edamame cannot read.

### Considered and rejected

edamame can report locations (`:location?`, `:end-location`) and calls an
`:uneval` hook for `#_`. A reader-based version would need row/column to
offset conversion, would get no location for a discarded keyword or
string, and would blank nothing in a file edamame cannot read. The
balanced-delimiter scan over masked text has none of those gaps, and the
repo-wide comparison below checks it against the reader.

## Testing Plan

1. New tests:
   - `stale-references-lexical-test`: `masked-text`, and `form-end` on a
     token, a string or character literal holding a paren, a collection,
     each prefix kind, `#_`, metadata, a tagged literal, a reader
     conditional, a closing delimiter and an unclosed collection.
   - `stale-references-unevaluated-test`: `evaluated-text` blanks 19
     unevaluated-form shapes whole and keeps the code on both sides. It
     keeps five look-alikes, runs an unclosed rich comment to the end,
     stops a `#_` at its vector's closing bracket, and blanks forms at the
     start, at the end and side by side.
   - `stale-references-prose-test`, gate level, with git fixtures:
     - Deleting rich-comment lines that alone name `:workflow/id`,
       `:no-secrets` and the def `workflow` passes. On main it is denied
       for `:workflow/id`, `:no-secrets`, `workflow` and `:gates`.
     - Renaming a key in code is still denied while a rich comment or a
       `#_` form keeps the old key, with `survives-in` empty. On main both
       pass.
     - A rich comment whose string and character literal hold unbalanced
       parens does not hide the rename after it.
     - `code-text` blanks a rich comment holding a 200,000-character
       string without overflowing the stack.
2. On main's sources, the rich-comment deletion test and both "still
   names" cases fail. The unbalanced-paren test passes on main too: it
   guards the new scanner, not the old gate.
3. Mutants, each killed: no prose masking (8 failures), `#_` taking one
   form (4), and no reader-boundary lookbehind (2).
4. Repo-wide oracle over 4,102 `.clj`, `.cljc`, `.cljs` and `.bb` files
   under `bases`, `components`, `projects`, `development`, `tasks`, `scripts`
   and `test`:
   - `evaluated-text` keeps each file's length and line breaks, and running
     it twice gives the same text.
   - edamame reads the result as the original's forms minus top-level
     `(comment ...)` forms. Forms are compared printed, with auto-gensym
     numbers normalized.
   - All 4,102 files agree.
5. Cost: `evaluated-text` on a 780,000-character file holding 40,000
   unevaluated forms takes 320 ms, and it grows linearly with the file.
   A first version blanked one span at a time by copying the whole text
   and took 25 s on that file.
6. Every gate test namespace: 337 tests, 1,292 assertions, 0 failures
   (`LANG=C.UTF-8`). Without a UTF-8 locale, two existing tests fail on
   main and here because their `café.clj` fixture name is mangled.
7. `clj-kondo --lint` on the changed files: 0 errors, 0 warnings.
8. Both commits ran the full pre-commit hook, with no bypass and no warn
   mode. That includes stratum-lint at the hook's pinned revision: every
   changed Clojure file passes with no findings.

### Known limits

- A `(comment ...)` nested where removing a form changes the shape, such as
  a map value or a reader-conditional branch, leaves an odd form count. edamame
  then cannot read the file, and `produced/tokens` falls back to every
  candidate, which was the behavior before
  [miniforge-ai/miniforge#2705](https://github.com/miniforge-ai/miniforge/pull/2705).
  The repo has no such use: outside docstrings and this PR's tests, every
  `(comment` starts a line.
- A `(comment` written against the token before it, as in
  `:a(comment ...)`, is not matched: the reader-boundary check that keeps
  `x#_y` a symbol also skips it. It is read as code, as on main.
- `form-end` recurses once per nesting level inside an unevaluated form. It
  handles 1,000 levels; edamame, already on this path, overflows there.

## Deployment Plan

None. The gate keeps its keyword, messages and result shape.

## Related Issues/PRs

- Prose fix this extends:
  [miniforge-ai/miniforge#2680](https://github.com/miniforge-ai/miniforge/pull/2680).
- Namespace split that brought `stale_references.clj` to three strata:
  [miniforge-ai/miniforge#2701](https://github.com/miniforge-ai/miniforge/pull/2701).
  The card for this fix expected SL003 to block any commit to that file.
  After the split it does not, so neither warn mode nor a split PR is
  needed.

Base branch: `main`. Depends on: none.

## Checklist

- [x] Regression tests that fail on main
- [x] Every changed Clojure file at most three strata
- [x] Adversarial review and rules review
