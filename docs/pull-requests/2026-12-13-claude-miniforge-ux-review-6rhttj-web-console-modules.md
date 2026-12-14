<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): delegated actions replace inline handlers

## Overview

The web dashboard wrote 25 inline `onclick` and 5 `onchange` attributes into
its server-rendered markup. This PR removes all of them. Each control now
names its handler with `data-action` and passes its arguments as `data-*`
attributes. One delegated `click` listener and one `change` listener in
`app.js` dispatch through a lookup table of named handlers.

The kanban column filter is now a real `<button type="button">`. Tab
reaches it, and Enter or Space adds the status filter.

Row and page navigation now uses links instead of click handlers on
non-interactive elements.

The ES module conversion (JS-002, JS-003) is not in this PR. It does not
fit the 600-line PR budget together with this work. "What remains" below
lists it with the other open items.

## Motivation

`standards/miniforge/languages/javascript.mdc` (dewey 250) sets these rules:

- **JS-004**: no inline event handlers; bind with `addEventListener`
  against a `data-action` selector.
- **JS-005**: bind behaviour with `data-*`, not visual classes.
- **JS-007**: guard destructive actions; cancelling a workflow run needs a
  confirm dialog.
- **JS-008**: do not inject untrusted HTML.

The views broke JS-004 in six files. Two train actions built `fetch(...)`
calls as strings in Clojure. One catalog entry, `:layout/save-view-onclick`,
held JavaScript as a message. Repository names were pasted into JavaScript
string literals with a hand-written `js-escape`.

`standards/miniforge/languages/html.mdc` HTML-002 says buttons are actions
and links are navigation. Train rows, Run workflow, View bundle and stat
cards navigated with `location.href` in an `onclick`.

The kanban column heading was an `h3` with an `onclick`. Keyboard users
could not focus or activate it.

## Changes in Detail

### Commit 1: shell and workflow controls

- `views.clj`: Share, Refresh, Clear, Save view and the theme select
  carry `data-action`.
- `views/workflows.clj`: Pause, Resume and Cancel carry
  `data-action="workflow-command"`, `data-workflow-id` and `data-command`.
- `app.js`: adds the delegated dispatcher. Listeners sit on `document`, so
  markup that htmx swaps in later needs no rebinding. Lookup uses
  `Object.hasOwn`, so an unknown name does nothing.
- Cancel asks "Cancel this workflow run?" before it posts (JS-007).
- The workflow id is URL-encoded in the command path.
- `filters/persistence.js`: the share alerts and prompt come from the
  catalog. They no longer carry a check-mark glyph (UI-012).
- `en-US.edn`: removes `:layout/save-view-onclick`. Adds
  `:prompt/save-view-name`, `:share/saved-to-url`, `:share/link-copied`,
  `:share/copy-link-prompt` and `:workflow/cancel-confirm`.

### Commit 2: kanban column filter and filter modal

- `views/dag.clj`: the column heading holds a
  `<button type="button" class="column-filter-label">`. Its `aria-label`
  and `title` come from `:dag/filter-by-status-title`.
- Repository chips, checkboxes, text inputs, cloud options and the three
  modal close controls carry `data-action`. The modal root carries
  `data-filter-modal`, which the close handler finds with `closest`.
- The modal close button gains `aria-label` from `:action/close`.
- `js-escape` is removed. Values now travel as escaped attribute values,
  not as JavaScript source.
- `filters/ui.js` and `filters/init.js` select by `data-*`, not by visual
  classes (JS-005).
- `filters/ui.js` clears chip containers with `replaceChildren()` instead
  of `innerHTML = ''` (JS-008).

### Commit 3: fleet controls and navigation

- `views/fleet.clj`: the train name is a link. The row carries
  `data-action="follow-row-link"`, so a click anywhere on the row still
  opens the train. The handler clicks the row's link, and leaves a click
  on the link or another control to that element. A CSS stretched link
  was tried first and dropped: it needs `position: relative` on a `<tr>`,
  which not every engine honours. There the overlay spans the nearest
  positioned ancestor instead of the row.
- Run workflow (header and empty state) is an anchor.
- `fleet-action-onclick` becomes `fleet-data-action`. It returns the name
  `app.js` binds, or nil for an unknown action.
- Pause and Merge Next on the train page carry `data-train-id` and
  `data-train-action`. `app.js` posts with `URLSearchParams`, then shows a
  catalog toast and fires `refresh` on the body.
- The train detail listens for that event. It reloads from
  `/train/<id>` and swaps in the `.train-detail` it finds there. The error
  view keeps that wrapper. Under htmx 2, a select that matches nothing
  swaps in nothing, so a reload that finds an error still shows it.
- A failure toast shows the response's `message` when it has one, then
  its `error` code. Only the operator-auth 401 sends both. Its message
  names the settings to configure; the code alone told the operator
  nothing.
- `en-US.edn` adds `:toast/train-action-applied` and
  `:fleet/error-train-action`.
- `server/handlers.clj`: `handle-api-train-action` answered
  `{:success true}` whatever happened. `train-action!` returns nil without
  a manager, for an unknown train or action, with no PR ready to merge, or
  on a manager error. `:success` now follows that result, so the new toast
  cannot report a change that did not happen.
- `views/evidence.clj`: both View bundle controls are anchors.
- `components/primitives.clj`: `stat-card` with `:href` renders as an
  anchor.

### CSS added

All values use existing tokens or `inherit`. No colour value changes.

- `.column-filter-label`: a button reset (`padding: 0`, `border: none`,
  `background: none`, `color: inherit`, `font: inherit`). Focus uses the
  existing global `:focus-visible` outline, `2px solid var(--border-active)`.
- `a.btn`: `display: inline-block`, `line-height: normal`,
  `text-decoration: none`. Link buttons keep the button box.
- `.stat-card`: `color: inherit`, `text-decoration: none`.
- `.train-row { cursor: pointer }` and `.train-row-link` (inherit
  colour, no underline).

### New UI elements (UI-030)

- The kanban column filter button lets a keyboard user filter the board
  by status. It looks the same as the old heading until it has focus.
- The train row link lets a keyboard user open a train with Tab and
  Enter.
- The train action toasts tell the user whether Pause or Merge Next
  changed the train. Before, these buttons gave no feedback at all.
- The cancel confirm dialog lets the user back out of cancelling a run.

### Behaviour changes

- Cancel now asks for confirmation. Pause and Resume do not.
- Train Pause and Merge Next now show a success or failure toast and
  refresh the view. Before, they posted silently.
- `/api/train/action` answers `{"success": false}` when the train did not
  change. It always answered `true` before; nothing read the answer.
- The share alerts are reworded and lose the check-mark glyph.
- The train row shows a pointer cursor. Middle-click and
  "open in new tab" now work on the train name, Run workflow, View bundle
  and stat cards.
- `window.miniforge.switchTheme`, `.postWorkflowCommand` and `.fleet` are
  removed. Only the removed inline handlers called them.

### Stratum lint

`views.clj` (7 layers), `views/dag.clj` (7), `views/workflows.clj` (6) and
`views/evidence.clj` (4) exceed the layer budget on main (SL003). The
commits that touch them used `MINIFORGE_STRATUM_BUDGET_MODE=warn`. A
check of main and of this branch gives the same layer count per file.
The new test namespace passes with no findings.

## Testing Plan

### Automated

- Web-dashboard suite: 26 namespaces through the shared runner, plus
  `views.delegated-actions-test`. Main at #2918: 351 tests, 1152
  assertions. This branch: 358 tests, 1201 assertions, 0 failures.
- `bb pre-commit` passed before each commit. Commit budgets were 116, 129
  and 191 lines. Smoke: 395 tests, 1551 assertions. GraalVM: 17 tests,
  876 assertions.
- `bb pr-budget`: 476 of 600 lines.
- `node --check` passes for `app.js`, `filters/ui.js`, `filters/init.js`
  and `filters/persistence.js`.

`views/delegated_actions_test.clj` renders every migrated surface. It
checks that the HTML has no `on*=` attribute. It checks that each control
carries its `data-action` and arguments. It checks that the train detail
reloads on `refresh`, and that its error view keeps the wrapper. It
checks that navigation
renders as links. It checks that the column filter is a button with a
catalog name. It checks that a hostile repository name stays one escaped
attribute value. With `dag.clj` and `fleet.clj` from main, all six tests
fail: 28 failures and 4 errors.

### Browser

A Playwright script drove headless Chromium against a real dashboard
server. The page documents were fixture HTML rendered by the real views.
Static assets, `/api` and the WebSocket came from the server. It ran 48
checks:

- No live DOM node on any page has an `on*` attribute.
- Tab reaches the BLOCKED column button. It is `BUTTON type=button` and
  shows a solid 2px outline under `:focus-visible`.
- Enter adds `entity-status=blocked`. Space on READY adds `ready`.
- Clear, the repository chip, the three modal close controls, the theme
  select, Save view, Share and Refresh work.
- The text filter, cloud option and checkbox set filters. Reopening the
  modal restores their state.
- Fleet + Repo, Discover and Sync post to their endpoints. A refused
  action shows a failure toast.
- A click anywhere on a train row opens the train, and so does Tab then
  Enter on its link.
- Train Pause posts `/api/train/action?train-id=train-1&action=pause`.
- Workflow Pause posts. Cancel asks first; dismissing sends nothing.
- Eight before-and-after element crops are byte-identical PNGs.

The focus ring was also checked in the light, dark and high-contrast
themes.

A second script served two renders of the train page and fired `refresh`
on the body. The detail reloaded once and showed the newer render. When
the reload answered with the error view, the error replaced the detail.
Both runs left exactly one `.train-detail` and no page errors.

The server had no operator session, so mutations returned 401. The nine
console errors for those 401 responses were expected. One race is not
from this change. A navigation during the WebSocket handshake logs
"WebSocket error" from unchanged code. In 30 reloads it appeared 8 times
with main's markup and 3 times with this branch.

## Deployment Plan

No migration or configuration change. Ship with the next dashboard
release. Browsers load the new `app.js` on the next page load.

## Related Issues/PRs

- Rules: `languages/javascript.mdc` (250), `languages/html.mdc` (270),
  `frameworks/browser-security.mdc` (331), `foundations/ui-restraint.mdc`
  (060), `foundations/localization.mdc` (050).
- Follow-up: the ES module conversion below.

## What remains

- **JS-002 and JS-003**: the scripts still load as classic scripts and
  share `window.miniforge`. Markup no longer names it; main had 18 such
  lines in Clojure and the catalog. The JavaScript names it on 55 lines;
  main had 50. The dispatcher reads `window.miniforge.filters` and
  `window.miniforge.t`. A module draft measured 652 reportable lines on
  its own.
- The catalog still hydrates through an inline
  `window.MINIFORGE_MESSAGES` script. The module PR can move it to a
  `<script type="application/json">` block.
- `app.js` keeps a `filters` object and chip helpers that
  `filters/init.js` overwrites. `sendWorkflowCommand` and `queryEvents`
  have no caller. `filters.js` is not loaded. These are dead code
  (no-dead-code, dewey 008).
- **JS-006**: the async actions show no pending state.
- **JS-007 and BSEC-004**: Merge Next has no confirmation, and cancel has
  no blast-radius preview.
- `views/workflows.clj` keeps a JavaScript expression in an `hx-trigger`
  filter. htmx evaluates it.
- `htmx-ws.js` is loaded, but no markup uses `ws-connect`.
- **UI-013**: column labels are uppercased in code with `str/upper-case`.

## Checklist

- [x] No inline handler remains in `src` or `resources`
- [x] Each commit under 200 reportable lines; PR under 600
- [x] `bb pre-commit` passed before each commit
- [x] Web-dashboard suite green after each commit
- [x] New strings are in the catalog
- [x] Browser check of every migrated control
- [ ] ES module conversion (follow-up PR)
