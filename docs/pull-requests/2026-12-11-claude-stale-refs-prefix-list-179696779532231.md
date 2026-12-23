<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references finds importers that require through a prefix list

## Overview

`:stale-references` finds a producer family's importers by the literal
forms a file uses to require it (`import-needles`): the opening of a
require vector, `[ai.m.c`, and a quoted symbol, `'ai.m.c`. A file that
requires the family through a prefix list, `(:require (ai.m.c
[interface :as c]))`, holds neither, so it was never searched. A removed
def'd name it still calls passed the gate. For a dotted family,
`import-needles` now also gives the opening of a prefix list, `(ai.m.c`.

## Motivation

This is the one part of the closed miniforge-ai/miniforge#2671 that
still matters under the operator's split of this gate. After the split, a
removed def'd name that a file still references keeps denying, and a
removed keyword only warns. The split cannot deny what the gate never
searches, so a prefix-list importer has to be found first.

Until the split lands, the wider importer set also reaches non-namespaced
keywords, whose search is limited to importers. A prefix-list importer
that still reads a removed keyword is now listed as stale, as one that
requires through a vector already is.

## Changes in Detail

1. **`gate/stale_references.clj`**: `import-needles` adds `(` plus the
   family to its needles when the family has a dot. A single-segment
   family, such as `producer` for `producer.x`, gets no such needle:
   `(producer` would also open every call to a function named
   `producer`.
2. **`gate/test/.../stale_references_test.clj`**:
   - `check-lists-an-importer-requiring-through-a-prefix-list`: on a temp
     git repo, `ai.m.c.interface` renames `read-ledger`, and an importer
     that requires `(ai.m.c [interface :as c])` and calls
     `c/read-ledger` is listed as stale.
   - `import-needles-open-a-prefix-list`: `"a.b"` gives the prefix-list
     needle and `"producer"` does not.

## Limits

- A prefix list under a shorter prefix, `(ai.m [c.interface :as c])`,
  holds no needle for `ai.m.c` and is still not searched.
- A single-segment family's prefix-list importers, such as
  `(producer [x :as p])` for `producer.x`, are still not searched.
- A needle matches as a prefix, as the existing ones already do, so
  `(ai.m.c` also matches `(ai.m.core`. That only widens the files
  searched. A listed file still has to reference the removed token.

## Testing Plan

1. Both new tests fail on `main` (66b41fd). The end-to-end check passes
   there with no errors, and `import-needles "a.b"` gives two needles.
2. All 333 tests in the gate component's 31 test namespaces pass, with
   1265 assertions.
3. clj-kondo reports no findings on the changed files, and the hook's
   `stratum-lint --fix` leaves them as they are.

## Deployment Plan

No deployment step. The gate change takes effect when the next
`miniforge` build includes it.

## Related Issues/PRs

- Carved out of miniforge-ai/miniforge#2671, closed as superseded by the
  operator's split of `:stale-references` into denials for def'd names
  and warnings for keywords.
- The split also edits `stale_references.clj`, adding `keyword-token?`,
  so whichever merges second may need a textual conflict resolved.
  The two changes do not otherwise interact.

## Checklist

- [x] Both new tests fail without the fix and pass with it
- [x] All gate tests pass
- [x] Commit and PR budgets checked
- [x] Every changed namespace within three strata
