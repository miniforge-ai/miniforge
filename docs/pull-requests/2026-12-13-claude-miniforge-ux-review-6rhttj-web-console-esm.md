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
page head. A small `theme-boot.js` module in the head applies the stored
theme before first paint.

Two filter bugs are fixed on the way. Panel refreshes now carry the active
filters to the server, and the rebuilt URL no longer has a doubled `?`.

This PR follows #2919, the delegated-actions PR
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
  It keeps main's `</` to `<\/` escape; commit 10 widens it.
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

### Commit 8: filters reach the panel refreshes

`filters/apply.js` rewrote each refresh panel's `hx-get` to add the
filters. htmx reads `hx-get` when it processes an element, so the next
refresh still used the old URL. The server never saw the filters.

The rewritten URL was also built as `pathname + '?' + url.search`, and
`url.search` already starts with `?`. It is now `pathname + url.search`,
and `apply.js` calls `htmx.process` on the element so htmx reads the new
URL.

### Commit 9: the stored theme before first paint

Commit 2 made `app.js` wait for its whole module graph, so a stored theme
applied later than before. In two of three loads in the browser check,
the first frame showed the default theme.

`theme-boot.js` is a module with no imports. `page-head` loads it before
the stylesheet as `async` with `blocking="render"`. It sets the stored
`data-theme` as soon as it arrives. Browsers that support render blocking
hold the first paint for it; others run it without waiting for parsing or
the other modules. `app.js` still checks the value against its theme list
and owns switching and storage. A value it does not know renders as the
default until then, as the CSS styles only the known themes.

### Commit 10: the data block escapes every `<`

The `</` escape stops a value from closing the block. A value holding an
HTML comment opener could still move where the block ends. Inside script
data, a comment opener and then `<script` keep the next `</script>` from
closing it. `<` appears in the JSON only inside strings, so the block
now writes every `<` as `\u003c`. `JSON.parse` reads it back as the same
character.

### Load order

Module scripts are deferred. They run after parsing ends and before
`DOMContentLoaded`. Classic scripts at the end of the body ran during
parsing.

htmx wires its `refresh` triggers in its own `DOMContentLoaded` listener.
A refresh dispatched before then never reaches the panels. Filter init and
the WebSocket connect each send a refresh. Both now wait for
`DOMContentLoaded`. htmx added its listener from the head, so it runs
first.

`theme-boot.js` applies the stored theme from the head. `app.js`
normalizes it when it runs.

### CSS added

None. No colour value changes.

### New UI elements (UI-030)

None.

### Behaviour changes

- `DOMContentLoaded` listeners run in a new order: htmx, filter init, the
  filter modal observer, theme sync, then the WebSocket connect. Before,
  filter init ran last. The browser checks found no visible effect.
- The stored theme applies from the head, before first paint where the
  browser supports render blocking. Before, it applied once `app.js` had
  loaded at the end of the body.
- Panel refreshes now send the active filters, so a filtered panel shows
  only matching rows. Before, filters changed the chips and the page URL
  but not the panels.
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

- Web-dashboard suite, 27 namespaces through the shared runner. Base: 358
  tests, 1201 assertions. This branch: 361 tests, 1207 assertions,
  0 failures.
- The full suite passed after commits 1 and 2, and on the final head.
  The views tests passed after commits 3, 4 and 6.
- `bb pre-commit` passed before each commit. Commit budgets were 138, 183,
  50, 164, 30, 4, 0, 3, 29 and 44 lines.
- Pre-commit smoke: 395 tests, 1551 assertions. GraalVM: 17 tests, 881
  assertions.
- `bb pr-budget` against main, which now includes #2919: 559 of 600 lines.
- `node --input-type=module --check` passes for `app.js`, `i18n.js`,
  `theme-boot.js` and each `filters/*.js` file.

`views_test.clj` gains four tests:

- `layout-loads-app-js-as-the-module-entry` checks that the module scripts
  are `app.js` and `theme-boot.js`. The only classic scripts are the two
  vendored htmx files.
- `layout-applies-the-stored-theme-before-the-body` checks that
  `theme-boot.js` is an async, render-blocking module in the head, before
  the stylesheet.
- `layout-carries-the-catalog-as-a-json-data-block` parses the data block
  and compares it with the catalog. It also checks that no
  `MINIFORGE_MESSAGES` script remains.
- `layout-escapes-a-closing-tag-inside-the-catalog` renders hostile
  catalog values, a closing tag and a comment opener. The block must still
  parse to them, and no `<` may remain in it.

On the base commit, the first three of these fail, with 5 failures. With
main's `</` escape, the escape test fails on the comment opener.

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

A third script checks commits 8 and 9:

- With a stored dark theme, `<html>` has `data-theme="dark"` at the first
  rendered frame. It passed in 3 of 3 loads. Without `theme-boot.js` it
  failed in 2 of 3, with no theme set.
- With a stored filter, every `/api/trains` refresh after init carries
  it as a `filters` parameter the server can parse. No refresh URL has
  `??`. Without commit 8 the refreshes carried no parameters.

On the final head, the 48 original checks and the 17 added ones pass 62
of 65. The failures are the two layout checks above and the known
"WebSocket error" race.

The known "WebSocket error" race appeared on some runs, on base and on this
branch. Its source code is unchanged.

## Deployment Plan

No migration or configuration change. Ship with the next dashboard
release. Browsers load the module graph on the next page load.

## Related Issues/PRs

- Rules: `languages/javascript.mdc` (250), `foundations/no-dead-code.mdc`
  (008), `languages/clojure.mdc`, `workflows/pre-commit-discipline.mdc`.
- Follows #2919, the delegated-actions PR, now merged.

## What remains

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
