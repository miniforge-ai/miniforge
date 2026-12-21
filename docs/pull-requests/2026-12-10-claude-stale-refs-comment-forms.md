<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references ignores a rich comment's keywords and defs

## Overview

`:stale-references` counted the keywords written inside a top-level
`(comment ...)` form, and the names `def`'d there, as tokens the file
produces. Deleting or trimming a rich comment then read as removing those
tokens, and the gate denied the change wherever another file used the same
keyword. Nothing evaluates a `(comment ...)` body, so no other file can
depend on it. This change leaves comment forms out when the gate measures
what a file produced before the change.

## Motivation

Two dogfood runs on `phase-transition-graph-validator` lost a round to this.

1. Run 30: the implementer deleted example lines from the rich comment at
   the bottom of `components/phase/src/ai/miniforge/phase/interface.clj`.
   The gate denied `:workflow/id`, `:no-secrets`, `:syntax`, `:tokens`,
   `:gates`, `:test` and `:lint`. The next round put the comment back.
2. Run 50: the fourth implement round trimmed the same comment. The gate
   denied `:no-secrets`, `:syntax`, `:tokens`, `:gates` and `:lint`, the
   task's third implement failure in a row, and the run stopped there.

PR #2680 stopped the gate reading strings and `;` comments as code. A
`(comment ...)` form is still read as code, so these denials survived it.

## Changes in Detail

1. `components/gate/src/ai/miniforge/gate/stale_references/produced.clj`:
   1. `comment-form?`: a list headed by `comment` (unqualified or
      `clojure.core`).
   2. `row-offsets` and `code-outside-comments`: the content with each
      top-level comment form blanked to spaces, line breaks kept, by the
      row and column span the reader records for it. Rows end where the
      reader ends them (`\n`, `\r\n`, a lone `\r`), found in one pass
      over the line breaks, so a long last line costs no rescans. The
      reader counts columns in UTF-16 chars, as `subs` does, and the
      blanking writes one space per UTF-16 char, so a char outside the
      BMP keeps every later span in place. Unreadable content is
      returned as is.
   3. `tokens` reads keywords from the top-level forms that are not
      comment forms. A keyword the code also writes is still produced.
2. `components/gate/src/ai/miniforge/gate/stale_references.clj`:
   `removed-tokens` finds the before side's def'd-name candidates in
   `code-outside-comments`, so a name only a comment form defs, discarded
   with `#_` or not, is not a candidate. A name the code also defs still
   is.
3. `components/gate/test/ai/miniforge/gate/stale_references_produced_test.clj`:
   1. `produced-in` finds candidates as `removed-tokens` does.
   2. `rich-comment-produces-nothing`: comment-only keywords and defs are
      not produced; ones the code also has are; deleting the comment
      removes nothing, also when it holds a `#_` def; a key the code
      stops writing beside a deleted comment is still removed.
   3. `row-offsets-break-rows-as-the-reader-does`: row starts for each
      kind of line break, and one row for a 100,000-char line.
   4. `code-outside-comments-blanks-each-rich-comment`: the exact blanked
      text over several rows, with `\r\n` and lone `\r` breaks, and with
      an emoji in a comment before other comments; unchanged text for a
      nested comment form and unreadable content.
   5. `check-passes-a-deleted-rich-comment`: the whole gate, in a temp
      repo with an importer that writes the same keywords, passes a
      deleted rich comment.

Scope limits, unchanged by this PR:

- Only top-level comment forms are left out. One nested in a `defn` body,
  or inside a reader conditional, is still read.
- The after side is unchanged. A key the code stops writing but a comment
  form still shows counts as still named, as it did before this change.
- A `#_` discarded def outside a comment form is still a candidate, as on
  `main`: the reader records no span for a discarded form.

## Testing Plan

- On `main`, the new tests fail. The gate check denies `workflow`,
  `:budget`, `:syntax`, `:tokens` and `:gates` for a deleted rich comment.
- With this change: the whole gate component, 31 namespaces, 331 tests
  and 1261 assertions, 0 failures.
- Deleting `(comment #_(def workflow {}))`: `removed-tokens` gives
  `["workflow"]` on this PR's first commit, which dropped a comment-only
  def by reading it, and `[]` with this change.
- An emoji in one comment form before another comment form: on the
  second commit, which blanked by regex match, the blanked text was off
  by one and `removed-tokens` threw `StringIndexOutOfBoundsException`.
  With this change the text is exact and the result is `[]`.
- `row-offsets` on one line with no line break: the third commit's
  `re-seq` rescanned to the end from every position, 125 ms at 5,000
  chars and 7.8 s at 40,000 (babashka). The single pass takes 5 ms at
  400,000 and gives the same offsets for every kind of line break.
- Replay of the two runs through `stale-references/removed-tokens` with the
  real before and after `interface.clj`. Run 50 round 4 gives the five
  tokens above on `main` and `[]` with this change. Run 30 round 2 gives
  seven on `main` and `[]`.
- clj-kondo and stratum-lint clean on both files.

## Deployment Plan

None. The gate denies fewer changes; no config or data changes.

## Related Issues/PRs

Dogfood runs 30 and 50, finding 55b. Follows #2680 (strings and `;`
comments). #2671, open, changes other stale-references namespaces
(`check`, `platform`, `repo`, `route`) and does not touch `produced.clj`
or its test.

Base branch: `main`.

## Checklist

- [x] New tests fail on `main` and pass with the change
- [x] Real run inputs replayed
- [x] Adversarial review and pinned-standards check
