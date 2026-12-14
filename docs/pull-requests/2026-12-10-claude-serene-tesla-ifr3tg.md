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
producer, before and after, without them: each top-level rich comment
and each discarded form, at any depth, is blanked. A comment list nested
in a form is kept, as on main, since whether it is evaluated rests on the
forms around it. The consumer-side search is unchanged.

[miniforge-ai/miniforge#2724](https://github.com/miniforge-ai/miniforge/pull/2724)
merged while this was in progress. It covers top-level rich comments on
the before side only, by the spans edamame records. This PR covers that
case and the rest, so it replaces that PR's helpers and keeps its behavior
tests.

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

miniforge-ai/miniforge#2724 closed the first path, and the second for
candidates, for top-level rich comments only. On main, these still deny or
pass wrongly:

- A key that survives only in a rich comment or a `#_` form of the after
  content counts as still present, so its removal is not reported (denied
  before miniforge-ai/miniforge#2801, a warning since).
- Deleting a `#_` discarded def outside a rich comment removes its
  tokens.
- A file edamame cannot read keeps its rich comments' tokens.

This is the follow-up to the prose fix
([miniforge-ai/miniforge#2680](https://github.com/miniforge-ai/miniforge/pull/2680)),
which added `code-text`. This PR extends `code-text`.

## Changes in Detail

1. `stale-references.lexical` (new, 3 strata). It holds `prose-pattern`,
   moved from `stale-references` with `#!` added as a line comment right
   after whitespace, a comma or a delimiter, where a form always begins,
   and `masked-text`, which replaces each prose match
   with text of the same length: spaces for a line comment (`;` or `#!`),
   and `x`s inside quotes for a string or character
   literal, which ends a token right before it as the reader's `\` does.
   Every delimiter left is code, and offsets agree with the original.
   `form-head` finds where the form at an index starts, past whitespace,
   commas and `#!` comments (`space-pattern`), and the kind of
   its head (`form-heads`): `#_`, metadata (`^` or the older `#^`), a
   quote or syntax quote, an
   unquote or deref, a dispatch (`#(`, `#{`, `#?(`), a tag, a collection,
   or a token or string, which is whole. A tag holds a `#` after its
   first char, a `#` apart from its tag reads the tag and its payload as
   two forms, and a number ends at a reader
   macro or `:`, as the readers end them. `form-end` bounds the form by balanced delimiters, reading
   the forms each kind holds (`forms-read`), and a run of `#_` in a loop.
2. `stale-references.unevaluated` (new, 3 strata). `form-spans` reads the
   masked text form by form, as the reader does. At top level, a list
   headed by `comment` or `clojure.core/comment`, past any `#_` or
   metadata before the head (`list-head`), is a rich comment. Anywhere,
   `#_` with the form it discards is a span: the reader discards it in
   data too. A run of them is read in a loop, so its length costs no
   stack. A comment list nested in a form is kept, because whether it
   is evaluated rests on the forms around it: a quote, `case`, a local
   named `comment`, a reader conditional supplying `quote`, a splicing
   conditional, or any macro. The repo's 1,937 rich comments are all top
   level.

   `evaluated-text` blanks each span in one pass (`blank-spans`), keeping
   length and line breaks. A top-level form sits in no collection, so
   blanking it leaves every count of forms intact. Text nested deeper
   than the stack can walk is returned unchanged: `code-text` reads every
   changed file, Clojure or not, and a `StackOverflowError` would escape
   the gate. `stack-overflow?` matches it by class name, since Babashka
   1.12.215, the declared minimum, cannot resolve the class; any other
   Error escapes.
3. `stale-references`: `code-text` replaces the unevaluated forms, then
   blanks the prose. `removed-tokens` passes each before- and
   after-content through `evaluated-text` before `produced/tokens`,
   `produced/names` and `code-text` read it. `removed-per-file`,
   `producer-families` and the `survives-in` check reach both changes
   through `code-text` and `removed-tokens`. `stale-references.check` is
   unchanged.
4. `stale-references.produced`: back to its code before
   miniforge-ai/miniforge#2724, with `names` left where that PR moved it.
   `comment-form?`, `row-offsets` and `code-outside-comments` are removed,
   and `tokens` reads its content as given again. `removed-tokens` hands it
   content without its unevaluated forms, so the top-level rich comments
   that PR left out are already blanked. The test helper `produced-in` reads
   as `removed-tokens` does, and that PR's behavior tests are kept. Its unit
   tests of the removed helpers are gone. Their cases (a char outside the
   BMP, `\r\n` breaks, a nested comment, unreadable content) are in
   `stale-references-unevaluated-test` or `rich-comment-produces-nothing`.

Kept, by design: a list headed by another symbol (`comment-out`), and
every comment list that is not itself a top-level form: in quoted data,
`#(comment ...)`, a comment list with metadata on it, in a top-level
reader conditional, or nested in any form.

### Considered and rejected

- This PR's first version found `(comment` with a regex and a
  one-character lookbehind, and blanked a rich comment to spaces.
  Copilot's review found four faults, each reproduced:
  - It blanked a comment list in quoted data, so removing a key that data
    wrote passed.
  - It read the `'` ending a symbol (`v'`) as a quote prefix.
  - It missed a rich comment headed past a `#_`.
  - Blanking a map value left an odd count of forms, so edamame could not
    read the file and an unrelated read was reported as removed.

  A walk in context replaced it, and a rich comment read as `nil`.
- Copilot's review of the walk found four more faults, each reproduced:
  - A character literal masked as `x`s merged with the token before it,
    so `(comment\a ...)` had no `comment` head.
  - The head was not read past metadata, `(^:m comment ...)`.
  - `nil` merged with a token right before the comment, so
    `[:k(comment)]` read as `:knil`.
  - Two rich comments in a set or as map keys both read as `nil`, so
    edamame could not read the file.

  A character literal is now masked as a string and the head is read
  past metadata. A rich comment then read as its offset between spaces.
- Copilot's third review found that a local named `comment` shadows the
  macro, so `(defn emit [comment] (comment {...}))` calls it. Nested
  in code, only `clojure.core/comment` then counted; tracking bindings
  would be guesswork.
- Copilot's review of f6d51cc found that the offset could equal a number
  beside it: `#{22 (clojure.core/comment :a)}`, with the comment at
  offset 22, read as `#{22 22}`, which edamame refuses as a duplicate. A
  rich comment then read as `##NaN`, which equals nothing, not even
  itself.
- Copilot's review of 8c7a0d2 asked for a closer look at `#^` metadata.
  `#^` was read as a `#` token and then separate metadata, so
  `(#^:m comment ...)` at top level was kept. `form-heads` now reads
  `#^` as metadata.
- Copilot's review of 28fb9bc found two more nested cases, each
  reproduced as a regression against main:
  `(#?(:clj quote :cljs quote) [(clojure.core/comment {...})])`, where a
  conditional supplies `quote`, and
  `(case x #?@(:clj (clojure.core/comment {...})) {})`, where a splicing
  conditional supplies a `case` clause. A user macro that quotes its
  argument loses its data the same way. Each round of review had found
  another form around a nested comment list that changes whether it is
  evaluated, and only macroexpansion settles that. Replacing nested rich
  comments was dropped. Only top-level rich comments are blanked, where
  the reader evaluates every form, which every rich comment in the repo
  is. A top-level form sits in no collection, so the stand-ins the
  nested rule needed (`nil`, the offset, `##NaN`) and the contexts
  (quoted data, a dispatch's list or a metadata target) went with it.
- Copilot's review of 802b41e found three faults in the lexer, each
  reproduced against JVM Clojure, edamame 1.6.42 and tools.reader 1.5.2:
  - A number ran on through a reader macro, so `#_1':k` discarded `1'`
    and the quoted `:k` with it. The readers end a number at a reader
    macro, and edamame and tools.reader at `:` too, so `#_0:k` reads
    `:k` in bb and ClojureScript (the JVM refuses it).
  - A tag stopped at `#`, so `#my/config#_ {...}` read as a tag and a
    `#_` that discarded the payload. The readers keep the `#` in the tag.
  - Each `#_` in a flat run recursed, so a run of 5,000 overflowed the
    stack and the whole file came back unchanged, its discarded defs
    counted again. `form-spans` and `form-end` now read a run in a loop.

  The first two blanked a live key, so its removal passed.
- Copilot's review of b84d70b found two more reader rules, each
  reproduced against the three readers:
  - `#!` is a line comment, so a `#_` written in one, as in
    `#! #_\n(def defaults {...})`, discarded the live def on the next
    line. `prose-pattern` masked `#!` to the end of the line where no
    symbol char but a quote was right before it.
  - A tag may sit after whitespace, commas or a comment (`# my/config
    {...}`), so `#_# my/config {...}` discards the tag and its payload.
    Only `#_#` was blanked, and deleting that example reported its keys
    as removed. A second review of ca3dc85 found the tag may also follow
    metadata or a `#_` (`#_# #_ x ^:m my/config (def workflow {})`), so
    a `#` apart from its tag is now its own head (:tag-form), which reads
    the tag as a form and then the payload.
- Copilot's review of ca3dc85 found that the char before `#!` cannot
  tell whether a form begins there. After `#_`, in
  `[#_#! #_\n:ignored\n{...}]`, the readers read a comment and keep the
  map, which was blanked. After a quote inside a symbol, in
  `(def value'#! 1)`, they read the symbol `value'#!`, and masking erased
  the `)`. `space-pattern`, which the walk applies only where a form
  begins, now skips `#!` comments, and `prose-pattern` masks `#!` only
  right after whitespace, a comma or a delimiter, where a form always
  begins.
- edamame can report locations (`:location?`, `:end-location`) and calls an
  `:uneval` hook for `#_`. miniforge-ai/miniforge#2724 used the locations
  for top-level comments. A reader-based version needs row/column to
  offset conversion, gets no location for a discarded keyword or string,
  and replaces nothing in a file edamame cannot read. The walk over masked
  text has none of those gaps, and the repo-wide comparison below checks
  it against the reader.

## Testing Plan

1. New tests:
   - `stale-references-lexical-test`: `masked-text`, `form-head`'s kind
     for each head (`#^` among them) and where a number before a reader
     macro or `:`, and a tag holding `#` end, a `#` apart from its tag,
     `#!` masked after a line break but not after a quote or inside a
     symbol, `form-head` past a `#!` comment, and `form-end` on a token,
     a string or character literal holding a paren, a collection, each
     prefix kind, `#_`, metadata, a tagged literal (one whose tag holds
     `#_`, and one apart from its `#` past `#_` and metadata), a reader conditional, a closing delimiter and an unclosed
     collection.
   - `stale-references-unevaluated-test`: `evaluated-text` blanks 14
     top-level rich-comment shapes and 12 discarded-form shapes whole (a
     tag apart from its `#` among them), and keeps the code on both
     sides. It keeps 17 look-alikes and nested comment lists: quoted
     data, a fn, a map value, a reader conditional, a call to a local
     named `comment`, a tag holding `#_`, a `#!` comment naming `#_`, the
     symbol `value'#!`. It skips `#!` after `#_` or a number. It blanks only
     the number a `#_` discards before a reader macro or `:`, and a run of
     50,000 `#_` forms at top level and in a rich comment. It runs an
     unclosed rich comment
     to the end, stops a `#_` at its vector's closing bracket, in code and
     in quoted data, and blanks forms at the start, at the end, side by
     side, and right after a token, a symbol ending in a quote or a
     character literal. Text nested 100,000 deep comes back unchanged,
     and any other Error escapes.
   - `stale-references-prose-test`, gate level, with git fixtures:
     - Deleting rich-comment lines that alone name `:workflow/id`,
       `:no-secrets` and the def `workflow` passes. Before
       miniforge-ai/miniforge#2724 it was denied for `:workflow/id`,
       `:no-secrets`, `workflow` and `:gates`; on main it passes.
     - Renaming a key in code is still reported while a rich comment or
       a `#_` form keeps the old key, with `survives-in` empty: as a
       warning, since miniforge-ai/miniforge#2801, merged into this
       branch, warns on a removed keyword. On main neither is reported.
     - A rich comment whose string and character literal hold unbalanced
       parens does not hide the rename after it.
     - `code-text` blanks a rich comment holding a 200,000-character
       string without overflowing the stack.
     - `removed-tokens` removes nothing when a `#_` discarded def, or a
       top-level rich comment after `v'`, headed past a `#_` or metadata
       (`^` or `#^`), or whose head a character literal ends, is deleted.
       A comment list nested in a form still produces its key, so removing
       that key is reported: in quoted data (`'`, `(quote ...)`,
       `(^:m quote ...)`, `(#^:m quote ...)`), under a `quote` a reader
       conditional supplies, in a fn, as a call to a local named
       `comment`, and in a `case` clause a splicing conditional supplies.
       So is a key a reader reads after a discarded number (`#_0:k`,
       `#_1':k`), in the form a tag holding `#_` takes, or after a `#!`
       comment naming `#_`, at a line's start or after `#_`. Deleting
       `#_# #_ x ^:m my/config (def workflow {})` removes nothing.
   - `stale-references-produced-test`: `rich-comment-produces-nothing`
     also deletes a rich comment holding a char outside the BMP.
2. On main, which has miniforge-ai/miniforge#2724 and #2801, three new assertions
   fail: both "still names" cases and the `removed-tokens` case for a
   `#_` def. On 28fb9bc, the previous head, the nested cases for a
   conditional `quote`, a fn and a splicing `case` fail (3). On 802b41e,
   13 of the 16 number, tag and run assertions fail; the other three pin
   ends it already had (`@`, `~`, `##Inf`). On b84d70b, all 7 `#!` and
   spaced-tag assertions fail. On ca3dc85, the 5 `#!` assertions for
   `#_`, a number, a quote and a symbol fail. On 0745a73, the 4 for a `#`
   apart from its tag fail. The
   rich-comment deletion test passes on main since
   miniforge-ai/miniforge#2724 and failed before it. The unbalanced-paren
   test passes on main too: it guards the new scanner, not the old gate.
3. Mutants, each killed (failures in brackets):
   - no prose masking (10);
   - `form-end` stopping a `#_` at the form it discards (5);
   - `form-end` (1) or `form-spans` (1) recursing on a run of `#_`;
   - `#^` read as a token, not metadata (3);
   - a character literal masked as `x`s (3);
   - a list head not read past `#_` (6), or past metadata (4);
   - nested comment lists blanked too (21);
   - no rich comment blanked (34), only unqualified ones (1), or only
     qualified ones (33);
   - line breaks blanked too (3);
   - a nested `#_` kept (4);
   - a tag stopping at `#` (4), or starting with one (1); no
     `:tag-form` (4), one reading only its tag (3), or none after a
     comma (1);
   - the walk not skipping `#!` (3); no `#!` masked (1), one masked
     anywhere (2) or after a quote (2), or one masked as a string (1);
   - no number arm (8); a number not ending at `:` (3), `'` (2), `#` (3)
     or `%` (1); a number without a sign (1);
   - `stack-overflow?` matching every Error (1) or none (1 error).
4. Repo-wide oracle over 4,334 `.clj`, `.cljc`, `.cljs` and `.bb` files
   under `bases`, `components`, `projects`, `development`, `tasks`, `scripts`
   and `test`:
   - `evaluated-text` keeps each file's length and line breaks, and running
     it twice gives the same text.
   - edamame reads each result as exactly the original's forms without its
     top-level rich comments, 1,937 in all. Forms are compared printed,
     with auto-gensym numbers normalized.
   - All 4,334 files agree.
5. Cost: `evaluated-text` on a 780,000-character file holding 40,000
   unevaluated forms takes 0.9 to 1.15 s on this machine, as does the
   previous head timed alongside it, and it grows linearly with the file.
   A first version blanked one span at a time by copying the whole text
   and took 25 s on that file.
6. Every gate test namespace: 338 tests (main moved some lint tests out), 1,368 assertions, 0 failures
   (`LANG=C.UTF-8`). Without a UTF-8 locale, two existing tests fail on
   main and here because their `café.clj` fixture name is mangled.
7. `clj-kondo --lint` on the changed files: 0 errors, 0 warnings.
8. Babashka 1.12.215, the declared minimum, runs the CI job's steps:
   `bb check:bb-classpaths` loads every task's namespaces and
   `bb miniforge --help` starts. There `evaluated-text` gives the JVM's
   results, the number, tag, `#!` and 50,000-form run cases included, returns
   100,000-deep text unchanged and lets any other Error escape. 1.13.229 gives the same results.
9. Every commit ran the full pre-commit hook, with no bypass and no warn
   mode. That includes stratum-lint at the hook's pinned revision: every
   changed Clojure file passes with no findings. The merge of main skips
   the budget and stratum steps, as the hook does for every merge.

### Known limits

- A comment list inside a syntax quote, a tagged literal or a namespaced
  map (`#:ns{...}`) is read as data and kept, as on main, even where the
  reader would evaluate it.
- A rich comment nested in a form, or a top-level one inside a reader
  conditional or with metadata on it, is kept, as on main. Its keys and
  names still count. The repo has none.
- A `#!` comment the walk skips but the masking does not (after a quote,
  `#_` or a number) is masked as code, so an unclosed `"` in it opens a
  string.
- `form-spans` and `form-end` recurse once per nesting level. They handle
  1,000 levels; deeper text comes back unchanged. edamame, on the producer
  path, overflows at 1,000 already.

## Deployment Plan

None. The gate keeps its keyword, messages and result shape.

## Related Issues/PRs

- Top-level rich comments on the before side, replaced here:
  [miniforge-ai/miniforge#2724](https://github.com/miniforge-ai/miniforge/pull/2724).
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
