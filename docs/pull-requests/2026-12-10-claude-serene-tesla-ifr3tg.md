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
producer, before and after, as the reader evaluates it: each rich comment
reads as one inert form, `##NaN`, and each discarded form is blanked.
An unqualified `(comment ...)` counts only at top level, since a local
may shadow `comment` inside a form. The consumer-side search is unchanged.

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
  content counts as still present, so its removal passes.
- Deleting a `#_` discarded def outside a rich comment, or a
  `clojure.core/comment` nested in a fn, removes its tokens.
- A file edamame cannot read keeps its rich comments' tokens.

This is the follow-up to the prose fix
([miniforge-ai/miniforge#2680](https://github.com/miniforge-ai/miniforge/pull/2680)),
which added `code-text`. This PR extends `code-text`.

## Changes in Detail

1. `stale-references.lexical` (new, 3 strata). It holds `prose-pattern`,
   moved verbatim from `stale-references`, and `masked-text`, which
   replaces each prose match with text of the same length: spaces for a
   line comment, and `x`s inside quotes for a string or character
   literal, which ends a token right before it as the reader's `\` does.
   Every delimiter left is code, and offsets agree with the original.
   `form-head` finds where the form at an index starts and the kind of
   its head (`form-heads`): `#_`, metadata (`^` or the older `#^`), a
   quote or syntax quote, an
   unquote or deref, a dispatch (`#(`, `#{`, `#?(`), a tag, a collection,
   or a token or string, which is whole. `form-end` bounds the
   form by balanced delimiters, reading the forms each kind holds
   (`forms-read`).
2. `stale-references.unevaluated` (new, 3 strata). `form-spans` reads the
   masked text form by form, as the reader does, in a context:
   - top level, where a list headed by `comment` or
     `clojure.core/comment`, past any `#_` or metadata before the head,
     is a rich comment;
   - nested code, where only `clojure.core/comment` heads one: a local
     can shadow `comment` (`(fn [comment] (comment x))` calls it), and
     the repo binds `comment` as a local in 21 places but has no nested
     rich comment among its 1,915;
   - quoted data (after `'` or a syntax quote, in a `(quote ...)` form, a
     tagged literal's form, metadata), where a comment list is data;
   - a dispatch's list (`#(...)`, `#?(...)`) or a metadata target, code
     that is never itself a rich comment.

   `#_` with the form it discards is a span in every context: the reader
   discards it in data too. `evaluated-text` replaces each span in one
   pass (`blank-spans`): a discarded form with spaces, and a rich comment
   with `##NaN` between spaces, in its first run of seven blanked
   characters, which its head's `comment` always makes. `##NaN` reads as
   one form, so a map or reader conditional holding the comment keeps its
   count of forms; it equals no form, not even another `##NaN`, so a set
   or map holding it beside a number or another rich comment keeps
   distinct members and keys; the spaces keep it apart from the tokens
   beside it; and it is never a candidate token. Length and line breaks
   are kept. Text nested deeper than the stack can walk is returned
   unchanged: `code-text` reads every changed file, Clojure or not, and a
   `StackOverflowError` would escape the gate. `stack-overflow?` matches
   it by class name, since Babashka 1.12.215, the declared minimum,
   cannot resolve the class; any other Error escapes.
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
   that PR left out are already replaced. The test helper `produced-in` reads
   as `removed-tokens` does, and that PR's behavior tests are kept. Its unit
   tests of the removed helpers are gone. Their cases (a char outside the
   BMP, `\r\n` breaks, a nested comment, unreadable content) are in
   `stale-references-unevaluated-test` or `rich-comment-produces-nothing`.

Kept, by design: a comment list in quoted data, a list headed by another
symbol (`comment-out`), `#(comment ...)` (a fn whose body calls `comment`;
replacing the list would leave a `#` before `##NaN`), and a comment list
with metadata on it (`##NaN` takes no metadata).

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

  The walk in context replaced it, and a rich comment read as `nil`.
- Copilot's review of the walk found four more faults, each reproduced:
  - A character literal masked as `x`s merged with the token before it,
    so `(comment\a ...)` had no `comment` head.
  - The head was not read past metadata, `(^:m comment ...)`.
  - `nil` merged with a token right before the comment, so
    `[:k(comment)]` read as `:knil`.
  - Two rich comments in a set or as map keys both read as `nil`, so
    edamame could not read the file.

  A character literal is now masked as a string, the head is read past
  metadata, and a rich comment reads as its offset between spaces.
- Copilot's third review found that a local named `comment` shadows the
  macro, so `(defn emit [comment] (comment {...}))` calls it. Tracking
  bindings was rejected for the rule above: no nested rich comment
  exists in the repo, and a binding heuristic would be guesswork.
- Copilot's review of f6d51cc found that the offset could equal a number
  beside it: `#{22 (clojure.core/comment :a)}`, with the comment at
  offset 22, read as `#{22 22}`, which edamame refuses as a duplicate. A
  rich comment now reads as `##NaN`, which equals nothing, not even
  itself. edamame 1.6.42 and Babashka 1.12.215 and 1.13.229 read a set
  or map holding several.
- Copilot's review of 8c7a0d2 posted no findings but asked for a closer
  look at `#^` metadata and splicing reader conditionals. `#^` was read
  as a `#` token and then separate metadata, so
  `(#^:m quote [(clojure.core/comment {...})])` lost its quoted key and
  `(#^:m comment ...)` at top level was kept. Both regress against main,
  and `form-heads` now reads `#^` as metadata. A splicing conditional is
  covered under Known limits.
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
     for each head, and `form-end` on a
     token, a string or character literal holding a paren, a collection,
     each prefix kind, `#_`, metadata, a tagged literal, a reader
     conditional, a closing delimiter and an unclosed collection.
   - `stale-references-unevaluated-test`: `evaluated-text` replaces 13
     top-level rich-comment shapes with `##NaN` and 11
     discarded-form shapes with spaces, whole, and keeps the code on both sides. It keeps 11
     look-alikes, quoted data among them. It runs an unclosed rich comment
     to the end, stops a `#_` at its vector's closing bracket, and
     replaces forms at the start, at the end, side by side, right after a
     token, a symbol ending in a quote or a character literal, and a
     qualified one nested in a fn. A nested call to a local named
     `comment` is kept while a top-level rich comment beside it is
     replaced. Qualified rich comments read as one `##NaN` each in a map
     value, a reader-conditional branch and a set, a `#_` in quoted data is
     blanked, text nested 100,000 deep comes back unchanged, and any
     other Error escapes.
   - `stale-references-prose-test`, gate level, with git fixtures:
     - Deleting rich-comment lines that alone name `:workflow/id`,
       `:no-secrets` and the def `workflow` passes. Before
       miniforge-ai/miniforge#2724 it was denied for `:workflow/id`,
       `:no-secrets`, `workflow` and `:gates`; on main it passes.
     - Renaming a key in code is still denied while a rich comment or a
       `#_` form keeps the old key, with `survives-in` empty. On main both
       pass.
     - A rich comment whose string and character literal hold unbalanced
       parens does not hide the rename after it.
     - `code-text` blanks a rich comment holding a 200,000-character
       string without overflowing the stack.
     - `removed-tokens` removes nothing when a `#_` discarded def outside a
       rich comment, a qualified rich comment nested in a fn, or a rich
       comment after `v'`, headed past a `#_` or metadata, or whose head a
       character literal ends, is deleted. It removes nothing when
       qualified rich comments sit as a map value, set members or map keys,
       some beside a number equal to their offset, beside a removed read.
       A key right before a rich comment, deleted, is removed under its
       own name. A comment list in quoted data (with `'`, `(quote ...)`,
       `(^:m quote ...)` or `(#^:m quote ...)`) or a call to a local named
       `comment` still produces its key, so removing that key is
       reported.
   - `stale-references-produced-test`: `rich-comment-produces-nothing`
     also deletes a rich comment holding a char outside the BMP.
2. On main, which has miniforge-ai/miniforge#2724, both "still names"
   cases fail, as do the `removed-tokens` cases for a `#_` def and a
   `clojure.core/comment` nested in a fn. The other `removed-tokens` cases
   pass on main and guard against faults of this PR's earlier heads:
   - on 6700ff6, the first version, the cases for a rich comment after
     `v'`, each head shape, a map value, quoted data and a local
     `comment` fail (10 assertions);
   - on aea20f8, the cases for a metadata or character-literal head, set
     members, map keys, a key right before a rich comment,
     `(^:m quote ...)` and a local `comment` fail (7);
   - on f6d51cc, the local-`comment` case fails (1);
   - on 26b6b36, the set-member and map-key cases beside a number equal
     to the offset fail (2);
   - on 8c7a0d2, the `#^` head and `(#^:m quote ...)` cases fail (2),
     as does `form-head`'s kind for `#^` (1).

   The rich-comment deletion test passes on main since
   miniforge-ai/miniforge#2724 and failed before it. The unbalanced-paren
   test passes on main too: it guards the new scanner, not the old gate.
3. Mutants, each killed (failures in brackets):
   - no prose masking (9);
   - `#_` reading one form (2);
   - no quote scope (2);
   - a quote prefix reading code (3);
   - a dispatch's list and a metadata target read as code (2);
   - a list head not read past `#_` (4), or past metadata (2);
   - `#^` read as a token, not metadata (3);
   - a character literal masked as `x`s (3);
   - an unqualified `comment` heading a rich comment in nested code (2),
     or `clojure.core/comment` heading none (6);
   - a rich comment blanked rather than replaced (25), read as `nil` (25)
     or as its offset (25), or `##NaN` not spaced apart (24);
   - `stack-overflow?` matching every Error (1) or none (1 error).
4. Repo-wide oracle over 4,278 `.clj`, `.cljc`, `.cljs` and `.bb` files
   under `bases`, `components`, `projects`, `development`, `tasks`, `scripts`
   and `test`:
   - `evaluated-text` keeps each file's length and line breaks, and running
     it twice gives the same text.
   - With a rich comment's `##NaN` swapped for `nil`, edamame reads the
     result as the original's forms with each comment list outside a
     quote form replaced by `nil`. Forms are compared printed, with
     auto-gensym numbers normalized.
   - With `##NaN`, edamame reads every file, with the original's
     count of forms.
   - All 4,278 files agree.
5. Cost: `evaluated-text` on a 780,000-character file holding 40,000
   unevaluated forms takes 749 ms, and it grows linearly with the file.
   A first version blanked one span at a time by copying the whole text
   and took 25 s on that file.
6. Every gate test namespace: 341 tests, 1,358 assertions, 0 failures
   (`LANG=C.UTF-8`). Without a UTF-8 locale, two existing tests fail on
   main and here because their `café.clj` fixture name is mangled.
7. `clj-kondo --lint` on the changed files: 0 errors, 0 warnings.
8. Babashka 1.12.215, the declared minimum, runs the CI job's steps:
   `bb check:bb-classpaths` loads every task's namespaces and
   `bb miniforge --help` starts. There `evaluated-text` gives the JVM's
   results, returns 100,000-deep text unchanged and lets any other Error
   escape. Babashka 1.12.215 and 1.13.229 read a set holding `##NaN`
   beside a number equal to the rich comment's offset.
9. Every commit ran the full pre-commit hook, with no bypass and no warn
   mode. That includes stratum-lint at the hook's pinned revision: every
   changed Clojure file passes with no findings. The merge of main skips
   the budget and stratum steps, as the hook does for every merge.

### Known limits

- A comment list inside a syntax quote, a tagged literal or a namespaced
  map (`#:ns{...}`) is read as data and kept, as on main, even where the
  reader would evaluate it.
- An unqualified rich comment nested in a form is kept, as on main. The
  repo has none.
- A splicing reader conditional whose branch is itself a
  `clojure.core/comment` list (`#?@(:clj (clojure.core/comment :k))`)
  has that list replaced, although the reader splices its elements
  into the parent rather than evaluating it. Code like that cannot
  compile on that platform, since a macro has no value. The file stays
  readable, because edamame keeps reader conditionals unspliced.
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
