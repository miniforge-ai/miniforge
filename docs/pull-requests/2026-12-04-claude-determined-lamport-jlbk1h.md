<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references reads only whole tokens as removed

## Overview

The stale-references gate read keywords out of prose. It reported a
keyword as removed from a file whose text still contained it, and it
treated `:completed/` in a comment as a keyword. `content-tokens` now keeps
only the tokens that `token-present?` finds as whole tokens in the same
content, and `keyword-pattern` ends a match in `/` only for a keyword
whose name is `/`.

## Motivation

A Linux dogfood run of `work/spec-kanban-thrown-run.spec.edn` failed its
implement gate on consecutive attempts with this error:

```text
gate stale-references failed: ':failed' was removed by this change but is
still referenced by: bb.edn, docs/pull-requests/...
```

The implementer had not removed `:failed`. `workflow_runner.clj` has this
comment, unchanged by the run:

```clojure
;; happy path below marks :completed/:failed after drain;
```

The gate extracts and checks tokens with two different boundaries:

1. `keyword-pattern` starts a keyword after any character except a word
   character or `:`. It matches `:completed/` and also `:failed`, because
   `/` does not stop a match from starting.
2. `token-present?` counts a whole token only when no token constituent
   (`*+!?<>=./-`, a word character or `:`) precedes it. It finds no
   `:failed` in that comment.

`removed-tokens` extracts with (1) from the before-content and checks the
after-content with (2). For the same comment, a token was extracted from
the before-content but not found in the after-content, so the gate
reported a removal and listed every file that names `:failed`. The
repair loop sent the implementer back to fix a removal it had not made.

The implementer then reworded the comment, and the next attempt failed
on the other half of it:

```text
gate stale-references failed: ':completed/' was removed by this change
but is still referenced by: components/tui-views/src/.../schema.clj, ...
```

`keyword-pattern` had matched `:completed/`, trailing slash included. A
token containing `/` counts as namespaced, so the gate searched the whole
repo for that text and listed every file with a `:completed/...` keyword.
A keyword's name is never empty, so `:completed/` is not a keyword. The
one keyword shape that does end in `/` is a namespaced keyword whose name
is `/`, such as `:math//`.

## Changes in Detail

1. `gate/stale-references/content-tokens` filters its keyword and def-name
   matches through `token-present?`. `token-present?` becomes the one
   definition of a whole token, for extraction and for presence. A keyword
   that appears as a whole token anywhere in the content is still
   extracted. A match that never stands as a whole token, such as
   `:failed` in `:completed/:failed`, is dropped. Clojure code does not
   put a keyword directly after a token constituent, so the filter drops
   only matches inside prose and symbols.
2. The docstring states the contract: unchanged content removes nothing.
3. `keyword-pattern` ends a match in `/` only as `//`, the name `/`
   (`:math//`). In `:completed/:failed` it now matches `:completed`, which
   the filter then drops, because a `/` follows it. The comment
   contributes no token at all.

The rejected alternative was to copy `token-present?`'s lookbehind class
into `keyword-pattern`. That keeps two literal copies of one boundary,
and a later edit to one copy brings the bug back. With the filter, the
two cannot disagree.

Cost: `content-tokens` removes duplicate matches first, then runs one
`token-present?` scan of the content per distinct candidate.
`removed-tokens` already runs one scan per candidate over the
after-content, so the gate's scanning roughly doubles. Filtering before
deduplication would scan once per occurrence; a test pins one scan per
distinct candidate.

## Testing Plan

1. `removed-tokens-semantics`: identical before and after content
   containing the run's comment removes nothing; it fails on main
   (`[":failed"]`). Rewording the comment removes nothing; it fails
   without the `keyword-pattern` change (`[":completed/"]`). A removed
   `:math//` is reported; it fails on `eb4823c`, which truncated the
   match to `:math`.
2. `content-tokens-are-whole-tokens`: keyword-shaped matches after `/`,
   `.` and `-` are not extracted, nor is `:completed/`. `:math//` is
   extracted whole (fails on `eb4823c`). The same keyword is still extracted
   where it also appears as a whole token. Every extracted token is
   `token-present?` in its own content, across three fixtures. Six of
   these assertions fail on main.
3. `content-tokens-scans-each-distinct-candidate-once`: 50 copies of the
   comment produce no repeated `token-present?` scan. It fails when the
   filter runs before deduplication.
4. Ran all 26 gate test namespaces on the JVM: 255 tests, 935
   assertions, 0 failures. `changed-paths-are-listed-as-named-on-disk`
   needs a UTF-8 locale (`LANG=C.UTF-8`). Without one it fails on main
   too.

## Deployment Plan

No migration. The gate passes some changes it refused before: those whose
only "removed" tokens were matches inside prose. Real removals are judged
as before.

Not changed here: the consumer search (`referencing-files`, `first-hit`)
matches the token as a substring, so a removed `:ledger/skip` also flags
files that use `:ledger/skipped`. A whole-token filter there must still
count `alias/name` references to a def'd name, which `token-present?`
does not, so it is left for its own change.

## Related Issues/PRs

Found by the Linux dogfood loop running `work/spec-kanban-thrown-run.spec.edn`.

## Notes

1. `stale_references.clj` spans 6 layers on main (SL003). The commit
   used `MINIFORGE_STRATUM_BUDGET_MODE=warn` and adds no layer.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
- [ ] Copilot threads answered and resolved, CI green
- [ ] Merged

🤖 Generated with [Claude Code](https://claude.com/claude-code)
