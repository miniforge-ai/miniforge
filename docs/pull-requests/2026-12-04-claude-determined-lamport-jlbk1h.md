<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references reads only whole tokens as removed

## Overview

The stale-references gate reported a keyword as removed from a file whose
text still contained it. `content-tokens` now keeps only the tokens that
`token-present?` finds as whole tokens in the same content, so content that
did not change removes nothing.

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
repair loop sent the implementer back to fix a removal it had not made,
and the next attempt failed the same way.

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

The rejected alternative was to copy `token-present?`'s lookbehind class
into `keyword-pattern`. That keeps two literal copies of one boundary,
and a later edit to one copy brings the bug back. With the filter, the
two cannot disagree.

Cost: `content-tokens` now runs one `token-present?` scan of the content
per candidate token. `removed-tokens` already runs one scan per candidate
over the after-content, so the gate's scanning roughly doubles.

## Testing Plan

1. `removed-tokens-semantics`: identical before and after content
   containing the run's comment removes nothing. It fails on main
   (`[":failed"]`).
2. `content-tokens-are-whole-tokens`: keyword-shaped matches after `/`,
   `.` and `-` are not extracted. The same keyword is still extracted
   where it also appears as a whole token. Every extracted token is
   `token-present?` in its own content, across three fixtures. Five of
   these assertions fail on main.
3. Ran all 26 gate test namespaces on the JVM: 254 tests, 929
   assertions, 0 failures. `changed-paths-are-listed-as-named-on-disk`
   needs a UTF-8 locale (`LANG=C.UTF-8`). Without one it fails on main
   too.

## Deployment Plan

No migration. The gate passes some changes it refused before: those whose
only "removed" tokens were matches inside prose. Real removals are judged
as before.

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
