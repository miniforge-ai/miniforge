<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(web-dashboard): drop the unused htmx WebSockets extension

## Overview

Every dashboard page loaded `/js/htmx-ws.js`, a vendored copy of the
htmx `ws` extension. Nothing in the dashboard activates it. This PR
removes the script tag and then deletes the file.

## Motivation

The extension acts only on elements that set `hx-ext="ws"`, and it
reads `ws-connect` and `ws-send` on them. No view, template or script
in `components/` or `bases/` sets any of the three. `app.js` opens its
own WebSocket in `connectWebSocket`. Each page load fetched and parsed
467 lines that never ran.

## Changes in Detail

### Commit 1: stop loading it

- `views.clj`: `page-head` drops the `htmx-ws` script tag, and the
  `htmx-ws-script-path` constant goes with it.
- `views_test.clj`: `layout-loads-app-js-as-the-module-entry` now
  expects `htmx.min.js` as the only classic script.
- Two merge-resolution test fixtures,
  `curator_merge_resolution_scope_test.clj` and
  `merge_resolution_test.clj`, named the file as the source of their
  `====` comment banner. Their docstrings now name the extension's
  header, so they stay true after the deletion. The fixture strings
  are unchanged.

### Commit 2: delete the file

`components/web-dashboard/resources/public/js/htmx-ws.js` is deleted.
It is vendored third-party code, 380 reportable lines, so the commit
carries a commit-budget override with that rationale. The PR as a
whole is 393 reportable lines, under the 600 PR budget.

## Testing Plan

- `git grep htmx-ws` outside `docs/pull-requests` finds nothing.
- The web-dashboard suite, 27 namespaces including `views_test`, on
  main after the detail-pane PR (#2984): 368 tests, 1348 assertions,
  0 failures.
- `curator_merge_resolution_scope_test` and `merge_resolution_test`:
  10 tests, 22 assertions, 0 failures.
- `bb pre-commit` passed on both commits. The first ran with
  `MINIFORGE_STRATUM_BUDGET_MODE=warn`: `views.clj` reports SL003 with
  7 layers, the same count as main.

## Deployment Plan

No migration or configuration change. Pages make one fewer script
request.

## Checklist

- [x] Nothing sets `hx-ext="ws"`, `ws-connect` or `ws-send`
- [x] No reference to the file remains outside PR docs
- [x] Commit-budget override confined to the vendored-file deletion
- [x] `bb pre-commit` passed
