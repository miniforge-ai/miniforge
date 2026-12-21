<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): panel refresh fixes: hold in app.js, one request per refresh

## Overview

The workflow list panel skips a refresh while one of its cards is open.
The swap would otherwise close the card the operator is reading. That check was a
JavaScript expression inside the panel's `hx-trigger`. It is now a
`data-*` marker on the panel and its cards, read by one listener in
`app.js`.

The old check also searched the whole page. Archived cards share the
`workflow-card` class, so an open archived card stopped the live list from
refreshing. The new check looks only inside the panel.

Each dashboard refresh also fetched every panel twice. `dispatchRefresh`
fired the `refresh` event two times, and htmx queued a second request
behind the first. It now fires once.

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
- `app.js`: `dispatchRefresh` fired `refresh` on body through
  `htmx.trigger` and again through `dispatchEvent`. Every refreshing panel
  listens with `refresh from:body`, so each saw two events. With htmx's
  default queue, the second queued another request. It now dispatches
  once, as the filter scripts already do.

### CSS added

None.

### New UI elements (UI-030)

None.

### Behaviour changes

- Opening an archived card no longer stops the live workflow list from
  refreshing.
- A card opened in the live list holds the refresh as before.
- Each refresh fetches each panel once. A panel that swaps its own
  `outerHTML`, like the train detail, already fetched once: the queued
  request was dropped with the replaced element.

## Testing Plan

- Web-dashboard suite, 27 namespaces: 366 tests, 1328 assertions,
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

- Headless Chromium with a mocked WebSocket on the workflows page, three
  `state` pushes each run. Each push sent two `/api/workflows` requests
  on the base and one here.
- `bb pre-commit` passed. Commit budgets: 54 and 3 lines.
- `workflows.clj` has 6 layers (SL003) on the base and here. The first
  commit ran with `MINIFORGE_STRATUM_BUDGET_MODE=warn`.

## Deployment Plan

No migration or configuration change. Ship with the next dashboard
release.

## Related Issues/PRs

- Rule: `languages/javascript.mdc` (250), JS-004 and JS-005.
- Follows #2941, the Merge Next guard and pending-state PR, now merged.
  It also changes `app.js`.

## Checklist

- [x] No JavaScript in markup for the workflow list refresh
- [x] Behaviour selects on `data-*` attributes
- [x] New test fails on the base, passes here
- [x] Browser check of each case, with a mutant
- [x] One request per panel per refresh
- [x] `bb pre-commit` passed
