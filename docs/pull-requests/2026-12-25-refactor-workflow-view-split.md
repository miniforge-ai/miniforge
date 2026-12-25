<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(web-dashboard): split the workflow views to unblock edits

## Overview

`views/workflows.clj` in web-dashboard used six layers, and the limit is
three. The pre-commit stratum check refuses any commit that touches a file
over the limit, so no change to this file could be committed. This PR
moves the file's layers 0–2 to a new namespace,
`views.workflows.parts`, unchanged. It then fixes the `event-message`
docstring, the edit that was blocked.

## Motivation

The dependency-entity fix (PR #3343) found that the `event-message`
docstring calls `:event/message` the canonical key and `:message` the
legacy one. That is the belief that caused the bug: event-stream's
`create-envelope` sets `:message`, and no producer sets `:event/message`.
The docstring fix could not be committed, because the staged stratum
check failed on the existing file:

```text
views/workflows.clj:406:1: SL003 file uses 6 distinct layers (max 3);
split the namespace or extract a component
```

The 2026-07-24 stratum-lint baseline lists only SL004 for this file. The
SL003 came later, as the file grew. It blocks any edit to the workflow
views, including the planned localization work.

## Changes in Detail

1. New `components/web-dashboard/src/ai/miniforge/web_dashboard/views/workflows/parts.clj`
   holds the former layers 0–2 in their original order and with their
   strata unchanged:
   1. Layer 0: the duration constants, `format-time`, `format-cost`,
      `humanize-keyword`, the dependency label and badge helpers,
      `event-message`, `coalesce-metric`, `status-label`,
      `workflow-empty-state` and `workflow-panel-controls`.
   2. Layer 1: `format-duration-ms`, `dependency-display-name`,
      `dependency-detail-items` and `workflow-card-summary`.
   3. Layer 2: `dependency-summary`, `event-metric-items`,
      `workflow-card`, `workflow-metric-fields` and
      `workflow-dependency-section`.
2. `views/workflows.clj` keeps the fragments and pages
   (`workflow-events-fragment`, `workflow-list-fragment`,
   `workflow-panel-meta`, `workflow-detail-panel`, `workflows-view` and
   `workflow-detail-view`). They are now layers 0–2. The file refers the
   nine parts they use.
3. Five parts used by `views/workflows.clj` were private and are now
   public: `workflow-empty-state`, `workflow-panel-controls`,
   `workflow-card`, `workflow-metric-fields` and
   `workflow-dependency-section`. Nothing else in the moved forms
   changes. The kept forms change only their `:stratum` labels and layer
   headings.
4. No caller changes. `views.clj` delegates to the five public functions
   that stay in `views/workflows.clj`. `views/workflows_test.clj` calls
   only `workflow-list-fragment`, `workflow-detail-panel` and
   `workflows-view`. Nothing else requires the namespace.
5. A separate commit corrects the `event-message` docstring and comments.
   They now say that `:message` is the key `create-envelope` sets and that
   no producer sets `:event/message`. The code is unchanged.
6. A last commit ends the new file with a `(comment …)` block of REPL
   samples, as languages/clojure asks of a new namespace. The old file
   had none.

### Commit-budget override

The move commit is 445 reportable lines, over the 200-line commit
budget, and was committed with `MINIFORGE_COMMIT_BUDGET_OVERRIDE`. A move
counts each line twice, once deleted and once added. It cannot be split
into smaller commits. Any partial move leaves `views/workflows.clj` above
three layers, and the staged stratum check refuses that commit. The
whole PR is under the 600-line PR budget.

## Testing Plan

1. Text comparison with main. The script compared main's lines 22–267
   with the new `parts.clj` from its Layer 0 heading, and main's lines
   269–421 with `views/workflows.clj` from its Layer 0 heading. It found
   no differences beyond those listed:
   1. Moved forms: five lines, each `(defn- ...` changed to `(defn ...`
      for the five functions made public.
   2. Kept forms: the three layer headings (3, 4, 5 changed to 0, 1, 2)
      and the six `:stratum` labels on the same mapping.
   3. Namespace form: the added `:require` of the parts namespace.
2. `clj-kondo` on both files and `views.clj`: 0 errors, 0 warnings.
3. `bb lint:stratum-files` on both files passes. Warn mode was not used.
4. All 28 web-dashboard test namespaces, run on the move: 371 tests and
   1368 assertions, with 0 failures and 0 errors. The docstring commit
   changes only a docstring and comments.

## Deployment Plan

No deployment step. The rendered views are unchanged.

## Related Issues/PRs

1. PR #3343 fixed the dependency-entity message key and recorded the
   docstring finding this PR fixes.
2. `work/stratum-lint-baseline-2026-07-24.findings.txt` lists this
   file's earlier SL004 findings.

## Checklist

- [x] Moved forms compared with main, line by line
- [x] No caller or behavior change
- [x] Stratum lint passes on both files without warn mode
- [x] Commit-budget override and its reason recorded here
- [x] Web-dashboard tests pass
