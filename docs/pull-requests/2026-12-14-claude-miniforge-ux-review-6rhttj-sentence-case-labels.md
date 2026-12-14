<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): sentence case for kanban columns and priority badges

## Overview

Two web console labels were uppercased in code: the kanban column names
("BLOCKED") and the decision priority badges ("CRITICAL"). Both now come
from the message catalog in sentence case.

## Motivation

`standards/miniforge/foundations/ui-restraint.mdc` UI-013 asks for
sentence case in labels and headings, and no uppercase text in the
catalog. The two labels called `str/upper-case` on a keyword name, so
the catalog never held them at all.

## Changes in Detail

- `views/dag.clj`: the kanban loop pairs each status with a catalog key,
  `:dag/column-blocked` through `:dag/column-done`. The column button
  shows that message. The unused `clojure.string` require is dropped.
- `views/control_plane.clj`: `priority-label` looks the badge text up in
  `priority->label-key` (`:cp/priority-critical` through
  `:cp/priority-low`). Priorities are open by convention in
  `supervisory-state`, so a priority the catalog does not name shows its
  own name. The unused `clojure.string` require is dropped.
- `en-US.edn`: the eight new messages.

### Behaviour changes

- Kanban columns read "Blocked", "Ready", "Running" and "Done".
- Priority badges read "Critical", "High", "Medium" and "Low".

The column filter's `data-filter-value` and accessible name are
unchanged.

## Testing Plan

- Web-dashboard suite, 26 namespaces through the shared runner: 352
  tests, 1156 assertions, 0 failures. `views.delegated-actions-test`: 6
  tests, 51 assertions, 0 failures.
- `kanban-columns-read-in-sentence-case` checks each column name against
  the catalog and that no button reads in capitals.
- `decision-item-renders-priority-badge` checks each badge text, and the
  fallback for an unnamed priority.
- With `dag.clj` and `control_plane.clj` from main, the two tests fail
  10 assertions.

## Deployment Plan

No migration or configuration change.

## Related Issues/PRs

Rule: `foundations/ui-restraint.mdc` UI-013.

## What remains

Many catalog strings are in title case, such as "No Agents Registered"
and "Agent Control Plane". UI-013 asks for sentence case there too. That
is a copy pass across the catalog, not a code change.

## Checklist

- [x] No `str/upper-case` on a label in the web dashboard views
- [x] Labels come from the catalog
- [x] Tests fail on main, pass here
- [x] `bb pre-commit` passed
