<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): mark a detail page's own pane in the sidebar

## Overview

A train or workflow detail page marked Task status as the active
sidebar item. It also switched the filter context to Task status and
saved that choice. Each page now names its pane, and a detail page
names the pane of its list.

## Layer

Presentation: the web dashboard's page layout and views.

## Depends on

The sentence-case PR, #2976 (merged), whose `title->pane` this PR
removes.

## Motivation

`layout` found the active pane by matching the page title against the
sidebar labels. A detail page has its own title, such as "Train:
Release", so no label matched and `title->pane` fell back to
`:task-status`.

Two things followed:

- The sidebar marked Task status active on a PR fleet or workflow page.
- `body[data-current-pane]` read `task-status`. The filter scripts take
  the pane from that attribute and save it. Opening a train detail
  therefore moved the operator's filter context to Task status.

## Changes in Detail

- `views.clj`: `layout` takes the pane first: `(layout pane title &
  body)`. `page-body` and `dashboard-shell` pass it on. `title->pane` is
  gone.
- Views name their pane:
  - dashboard, `:dashboard`;
  - fleet and train detail, `:fleet`;
  - kanban, `:task-status`;
  - evidence, `:evidence`;
  - workflows and workflow detail, `:workflows`;
  - control plane, `:control-plane`.
  The error variants of the two detail pages keep the pane of their
  list.
- Tests: the two `title->pane` tests go. Layout calls and the mock
  layouts in the fleet tests take the pane.
  `detail-pages-mark-the-pane-of-their-list` is new.

### Behaviour changes

- On a train detail page, PR fleet is the active sidebar item and the
  filter context is PR fleet. On a workflow detail page, both are
  Workflows.
- Opening a detail page no longer moves the saved filter context to
  Task status.

### Stratum lint

`views.clj` (7 layers), `views/dag.clj` (7), `views/evidence.clj` (4)
and `views/workflows.clj` (6) exceed the layer budget (SL003). The base
has the same counts, so the commit ran with
`MINIFORGE_STRATUM_BUDGET_MODE=warn`.

## Testing Plan

- Web-dashboard suite, 27 namespaces through the shared runner: 368
  tests, 1348 assertions, 0 failures. Main at #2976 has 369 and 1347,
  with the two `title->pane` tests.
- `detail-pages-mark-the-pane-of-their-list` checks both detail pages
  and their error variants for `data-current-pane` and the active nav
  item. With the base views it fails 8 assertions.
- `bb pre-commit` passed. Commit budget: 120 lines. `bb pr-budget`:
  120 of 600 lines.

## Deployment Plan

No migration or configuration change.

## Related Issues/PRs

- Rule: `foundations/ui-restraint.mdc`.
- Follows the sentence-case PR, which listed this as remaining.

## Checklist

- [x] Each view names its pane
- [x] Detail pages and their error pages use the pane of their list
- [x] `title->pane` removed with its tests
- [x] New test fails on the base, passes here
- [x] `bb pre-commit` passed
