<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): sentence case for the dashboard's labels and headings

## Overview

Two web console labels were uppercased in code: the kanban column names
("BLOCKED") and the decision priority badges ("CRITICAL"). Both now come
from the message catalog in sentence case.

Forty-nine catalog strings were in title case, such as "No Agents
Registered" and "Agent Control Plane". They now use sentence case too.

## Motivation

`standards/miniforge/foundations/ui-restraint.mdc` UI-013 asks for
sentence case in labels and headings, and no uppercase text in the
catalog. The two labels called `str/upper-case` on a keyword name, so
the catalog never held them at all.

## Changes in Detail

### Commit 1: labels uppercased in code

- `views/dag.clj`: the kanban loop pairs each status with a catalog key,
  `:dag/column-blocked` through `:dag/column-done`. The column button
  shows that message. The unused `clojure.string` require is dropped.
- `views/control_plane.clj`: `priority-label` looks the badge text up in
  `priority->label-key` (`:cp/priority-critical` through
  `:cp/priority-low`). Priorities are open by convention in
  `supervisory-state`, so a priority the catalog does not name shows its
  own name. The unused `clojure.string` require is dropped.
- `en-US.edn`: the eight new messages.

### Commit 2: title case in the catalog

- `en-US.edn`: 49 strings move to sentence case. They cover nav items,
  page and section headings, buttons, stat labels, readiness and
  error-category badges, and empty-state headings. Acronyms and proper
  nouns keep their capitals (PR, CI, GitHub). Only the letter case
  changes.
- `views.clj`: `title->pane` matched the page title against literal
  strings. Changing the copy would have sent the fleet and task pages to
  the default pane. It now finds the sidebar item whose catalog label is
  the title.
- `views.clj`: the control plane page passed a raw `"Control Plane"`
  title, which no case matched. It now uses its nav label.
- Tests that asserted the old strings assert the new ones.

### Behaviour changes

- Kanban columns read "Blocked", "Ready", "Running" and "Done".
- Priority badges read "Critical", "High", "Medium" and "Low".
- Labels and headings read in sentence case, for example "PR fleet",
  "Merge next" and "No workflows yet".
- On the control plane page, the active nav item is now Control plane.
  Before, the page fell back to the default pane, so Task status was
  marked active. Its `data-current-pane` is now `control-plane`. The
  filter scripts ignore a pane outside their four filter panes, so the
  filters keep the operator's last pane.

The column filter's `data-filter-value` and accessible name are
unchanged.

## Testing Plan

- Web-dashboard suite, 27 namespaces through the shared runner: 359
  tests, 1208 assertions, 0 failures.
- `kanban-columns-read-in-sentence-case` checks each column name against
  the catalog and that no button reads in capitals.
- `decision-item-renders-priority-badge` checks each badge text, and the
  fallback for an unnamed priority.
- With `dag.clj` and `control_plane.clj` from main, the two tests fail
  10 assertions.
- `title->pane-maps-known-titles` adds the control plane title.
- `bb pre-commit` passed. `views.clj` has 7 layers (SL003) on main and
  here, so commit 2 ran with `MINIFORGE_STRATUM_BUDGET_MODE=warn`.
  Commit budgets: 47 and 82 lines. `bb pr-budget`: 131 of 600 lines.

## Deployment Plan

No migration or configuration change.

## Related Issues/PRs

Rule: `foundations/ui-restraint.mdc` UI-013.

## What remains

- Train and workflow detail pages also fall back to the default pane,
  so Task status is marked active there. Passing the pane to `layout`
  explicitly would fix it.
- The CLI catalog has title-case headings too, such as "Agent Control
  Plane" and "Fleet Status".

## Checklist

- [x] No `str/upper-case` on a label in the web dashboard views
- [x] Labels come from the catalog
- [x] Catalog labels and headings in sentence case
- [x] Tests fail on main, pass here
- [x] `bb pre-commit` passed
