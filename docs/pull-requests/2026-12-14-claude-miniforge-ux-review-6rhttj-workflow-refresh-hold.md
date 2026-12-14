<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): hold the workflow list's refresh in app.js, not in markup

## Overview

The workflow list panel skips a refresh while one of its cards is open.
The swap would otherwise close the card the operator is reading. That check was a
JavaScript expression inside the panel's `hx-trigger`. It is now a
`data-*` marker on the panel and its cards, read by one listener in
`app.js`.

The old check also searched the whole page. Archived cards share the
`workflow-card` class, so an open archived card stopped the live list from
refreshing. The new check looks only inside the panel.

## Motivation

`standards/miniforge/languages/javascript.mdc` (dewey 250):

- **JS-004**: behaviour is bound in JavaScript, not written into markup.
  The trigger filter
  `refresh[!document.querySelector('.workflow-card[open]')]` was code in
  an attribute, which htmx evaluates.
- **JS-005**: behaviour selects on `data-*` attributes, not visual
  classes. The filter selected `.workflow-card`.

## Changes in Detail

- `views/workflows.clj`: `#workflows-content` triggers on
  `refresh from:body` and carries `data-hold-refresh`. Each live workflow
  card carries `data-refresh-holder`.
- `app.js`: an `htmx:beforeRequest` listener cancels the request of an
  element marked `data-hold-refresh` while one of its own
  `data-refresh-holder` elements is open.
- `views/workflows_test.clj`: the panel's trigger and marker, the card's
  marker, and no trigger on the page with a filter expression.

### CSS added

None.

### New UI elements (UI-030)

None.

### Behaviour changes

- Opening an archived card no longer stops the live workflow list from
  refreshing.
- A card opened in the live list holds the refresh as before.

## Testing Plan

- Web-dashboard suite, 27 namespaces: 365 tests, 1226 assertions,
  0 failures.
- With `workflows.clj` from the base, the new test fails 4 assertions.
- Headless Chromium against the rendered workflows page, counting
  `/api/workflows` requests after a `refresh`:

  | State | This branch | Base | Listener removed |
  |---|---|---|---|
  | No card open | 1 | 1 | 1 |
  | Live card open | 0, card stays open | 0, card stays open | 1, card closes |
  | Live card closed again | 1 | 1 | 1 |
  | Only an archived card open | 1 | 0 | 1 |

- `bb pre-commit` passed. `workflows.clj` has 6 layers (SL003) on the
  base and here, so the commit ran with
  `MINIFORGE_STRATUM_BUDGET_MODE=warn`. Commit budget: 54 lines.

## Deployment Plan

No migration or configuration change. Ship with the next dashboard
release.

## Related Issues/PRs

- Rule: `languages/javascript.mdc` (250), JS-004 and JS-005.
- Follows the Merge Next guard and pending-state PR, which also changes
  `app.js`.

## Checklist

- [x] No JavaScript in markup for the workflow list refresh
- [x] Behaviour selects on `data-*` attributes
- [x] New test fails on the base, passes here
- [x] Browser check of each case, with a mutant
- [x] `bb pre-commit` passed
