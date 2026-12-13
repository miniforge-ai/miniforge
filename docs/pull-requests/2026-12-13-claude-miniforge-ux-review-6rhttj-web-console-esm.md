<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(web-dashboard): load the dashboard JavaScript as ES modules

## Overview

The dashboard's first-party JavaScript now loads as ES modules. `app.js` is
the one entry script. It imports `i18n.js` and `filters/index.js`, which
imports the six filter modules.

Nothing first-party reads or writes `window.miniforge` any more. The message
catalog is a `<script type="application/json">` data block, not an inline
script that sets `window.MINIFORGE_MESSAGES`.

The vendored `htmx.min.js` and `htmx-ws.js` stay classic scripts in the
page head.

This PR builds on the delegated-actions PR
(`2026-12-13-claude-miniforge-ux-review-6rhttj-web-console-modules.md`),
which removed every inline handler.

## Motivation

`standards/miniforge/languages/javascript.mdc` (dewey 250) sets these rules:

- **JS-002**: no globals. Each script wrote into a shared `window.miniforge`
  object, and the filter scripts shared `window.miniforgeFilterRuntime`.
- **JS-003**: use ES modules with `import` and `export`. The scripts were
  classic scripts whose load order carried their dependencies.

The global also hid dead code (no-dead-code, dewey 008). `app.js` kept a
`filters` object and chip helpers. `filters/init.js` overwrote that object
on every page load. `sendWorkflowCommand` and `queryEvents` had no caller.
`filters.js` was not loaded by any page.

The catalog script was executable inline JavaScript. A JSON data block is
data the browser does not run.

## Changes in Detail

### Commit 1: delete dead dashboard JavaScript

- `app.js`: removes the `filters` object, `addFilterChip`,
  `removeFilterChip`, its own `applyFilters`, `activeFilters`,
  `sendWorkflowCommand` and `queryEvents`. Each was checked for callers
  first. Outside this group, only the `window.miniforge` export block named
  them.
- `app.js`: removes that export block. Its other members, `cycleTheme`,
  `getCurrentTheme` and `getAvailableThemes`, had no caller outside
  `app.js`.
- `filters.js`: deleted. It was a legacy stub that no page loaded.
- `en-US.edn`: removes `:toast/link-copied`, `:filter/cloud-only-label`,
  `:filter/chip-label-op` and `:filter/chip-label-text`. Only the deleted
  code used them.

### Commit 2: app.js and the filter scripts become modules

- `filters/runtime.js` exports `createFilterRuntime`. It no longer merges
  into an existing global runtime.
- `state.js`, `persistence.js`, `apply.js`, `ui.js` and `init.js` each
  export a `registerFilter…(runtime)` function. The bodies keep their
  indentation, so most of the diff is the wrapper.
- `filters/index.js` is new. It creates the runtime, registers the modules
  in the old load order, and exports `filters`, the runtime's API.
- `filters/ui.js` calls the chip menu actions through `runtime.callApi`,
  not through `window.miniforge.filters`.
- `app.js` imports `filters` and calls it directly. `filterApi()` is gone.
- `views.clj`: `footer-scripts` emits one `<script type="module">` for
  `app.js`. `filter-script-paths` is gone.

### Commit 3: the catalog becomes a JSON data block

- `views.clj`: `messages-hydration-script` becomes `messages-data-block`.
  It emits `<script id="miniforge-messages" type="application/json">`.
  It keeps the `</` to `<\/` escape.
- `i18n.js` parses that block once, when it loads.

### Commit 4: i18n becomes a module

- `i18n.js` exports `t` and no longer writes `window.miniforge.t`.
- `app.js`, `filters/ui.js` and `filters/persistence.js` import `t`.
- `views.clj`: the `i18n.js` script tag in `page-head` is gone. The module
  graph loads it.

### Commit 5: const and let in app.js

`app.js` declares its variables with `const`, or `let` where a value is
reassigned. JS-003 allows no `var`.

### Commits 6 and 7: test and style follow-ups

The catalog test compares the whole data block with the catalog. A blank
line at the end of `i18n.js` is removed.

### Load order

Module scripts are deferred. They run after parsing ends and before
`DOMContentLoaded`. Classic scripts at the end of the body ran during
parsing.

htmx wires its `refresh` triggers in its own `DOMContentLoaded` listener.
A refresh dispatched before then never reaches the panels. Filter init and
the WebSocket connect each send a refresh. Both now wait for
`DOMContentLoaded`. htmx added its listener from the head, so it runs
first.

Theme init still runs at once, when `app.js` runs.

### CSS added

None. No colour value changes.

### New UI elements (UI-030)

None.

### Behaviour changes

- `DOMContentLoaded` listeners run in a new order: htmx, filter init, the
  filter modal observer, theme sync, then the WebSocket connect. Before,
  filter init ran last. The browser checks found no visible effect.
- The stored theme applies when the whole module graph has loaded. Before,
  it applied once `app.js` alone had loaded. A page can paint before
  either.
- One failing module now stops all first-party JavaScript. Before, each
  script failed on its own.
- These globals are gone: `window.miniforge`, `window.miniforgeFilterRuntime`
  and `window.MINIFORGE_MESSAGES`. Functions and `var` names at the top of
  `app.js` are no longer `window` properties.
- `/js/filters.js` now returns 404. No page loaded it.
- The four unused catalog keys are removed.

### Stratum lint

`views.clj` exceeds the layer budget on main with 7 layers (SL003). The
commits that touch it used `MINIFORGE_STRATUM_BUDGET_MODE=warn`. This
branch keeps the same 7 layers. The stratum autofix moved two helpers and
one test in `views_test.clj` to higher layers.

## Testing Plan

### Automated

- Web-dashboard suite, 27 namespaces through the shared runner. Base: 357
  tests, 1195 assertions. This branch: 359 tests, 1197 assertions,
  0 failures.
- The full suite passed after commits 1 and 2, and on the final head.
  The views tests passed after commits 3, 4 and 6.
- `bb pre-commit` passed before each commit. Commit budgets were 138, 183,
  50, 164, 30, 4 and 0 lines.
- Pre-commit smoke: 395 tests, 1551 assertions. GraalVM: 17 tests, 881
  assertions.
- `bb pr-budget`: 521 of 600 lines.
- `node --input-type=module --check` passes for `app.js`, `i18n.js` and
  each `filters/*.js` file.

`views_test.clj` gains three tests:

- `layout-loads-app-js-as-the-module-entry` checks that `app.js` is the one
  module script. The only classic scripts are the two vendored htmx files.
- `layout-carries-the-catalog-as-a-json-data-block` parses the data block
  and compares it with the catalog. It also checks that no
  `MINIFORGE_MESSAGES` script remains.
- `layout-escapes-a-closing-tag-inside-the-catalog` renders a hostile
  catalog value. The block must still parse to that value.

On the base commit, all three tests fail, with 5 failures. With the `</`
escape removed, the escape test fails.

### Browser

The Playwright harness from the previous PR drove headless Chromium against
a real dashboard server. Its 48 checks give 46 passes on this branch.

The two failures are layout checks against older fixtures:
`run-workflow-empty` and `train-name`. They fail the same way on the base
commit.

A second script adds 17 checks, and they all pass:

- No page sets `window.miniforge`, `MINIFORGE_MESSAGES` or the filter
  runtime global. Each first-party script is a module.
- The connection label shows the catalog text "Connected".
- A pushed `workflow/started` event shows a catalog toast and refreshes
  the panels.
- The refresh after the socket's first message reaches htmx.
- Ctrl+Shift+T cycles auto, light and dark. The chosen theme survives a
  reload.
- A stored filter refreshes the panels at `DOMContentLoaded`, and its chip
  shows catalog text.
- As a control, nothing refreshes within 100 ms of `DOMContentLoaded`
  without a stored filter.

A mutant that ran filter init at once failed the stored-filter check.

The known "WebSocket error" race appeared on some runs, on base and on this
branch. Its source code is unchanged.

## Deployment Plan

No migration or configuration change. Ship with the next dashboard
release. Browsers load the module graph on the next page load.

## Related Issues/PRs

- Rules: `languages/javascript.mdc` (250), `foundations/no-dead-code.mdc`
  (008), `languages/clojure.mdc`, `workflows/pre-commit-discipline.mdc`.
- Builds on the delegated-actions PR, which this branch is stacked on.

## What remains

- `filters/apply.js` rewrites `hx-get` after htmx has read it, without
  `htmx.process`. Panel refreshes therefore ignore filters.
- `filters/apply.js` joins `url.pathname`, `?` and `url.search`. The
  search part already starts with `?`, so the path gets `??`.
- The data block escapes `</` but not `<!--`. The catalog is trusted
  configuration.
- `htmx-ws.js` is loaded, but no markup uses `ws-connect`.
- Carried over from the previous PR: JS-006, JS-007 and BSEC-004, the
  `hx-trigger` expression, and UI-013.

## Checklist

- [x] First-party JavaScript loads as ES modules
- [x] No first-party code reads or writes `window.miniforge`
- [x] Each commit under 200 reportable lines; PR under 600
- [x] `bb pre-commit` passed before each commit
- [x] Web-dashboard suite green
- [x] Browser checks of filters, theme, toasts and the WebSocket refresh
