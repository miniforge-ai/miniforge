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
   2. `def-heads` and `def-names`: the names a set of forms
      defs, with the same heads `stale-references/def-name-pattern`
      matches (`def`, `defn`, `defn-`, `defmacro`, `defmulti`).
   3. `tokens` reads keywords from the top-level forms that are not
      comment forms, and drops a def'd-name candidate when only a comment
      form defs it. A keyword or name the code also writes or defs is
      still produced.
2. `components/gate/test/ai/miniforge/gate/stale_references_produced_test.clj`:
   1. `rich-comment-produces-nothing`: comment-only keywords and defs are
      not produced; ones the code also has are; deleting the comment
      removes nothing; a key the code stops writing beside a deleted
      comment is still removed.
   2. `check-passes-a-deleted-rich-comment`: the whole gate, in a temp
      repo with an importer that writes the same keywords, passes a
      deleted rich comment.

Scope limits, unchanged by this PR:

- Only top-level comment forms are left out. One nested in a `defn` body,
  or inside a reader conditional, is still read.
- The after side is unchanged. A key the code stops writing but a comment
  form still shows counts as still named, as it did before this change.

## Testing Plan

- On `main`, the new tests fail. The gate check denies `workflow`,
  `:budget`, `:syntax`, `:tokens` and `:gates` for a deleted rich comment.
- With this change: the four stale-references test namespaces plus
  `gate.interface-test`, 74 tests and 299 assertions, 0 failures. The
  whole gate component, 31 namespaces, 329 tests and 1251 assertions, 0
  failures.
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
