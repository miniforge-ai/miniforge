<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): show only measured status in the web console

## Overview

The web console showed status it never measured. The header said
"Connected" before a socket existed and never changed. A ticker showed
"Build passing" and "3 PRs merged" from hardcoded strings. Stat cards
showed trend arrows with nothing to compare against. A button promised to
start PR reviews and only opened an alert. This PR removes or corrects
each of these. It also removes the banner tagline and emoji labels, and
deletes two unused files.

It follows the brand theme PR, miniforge-ai/miniforge#2699
(`2026-12-08-claude-miniforge-ux-review-6rhttj-dashboard-brand.md`),
now on `main`.

## Motivation

`foundations/ui-restraint` (dewey 060):

- UI-001: show only status the system measured.
- UI-002: a trend names its comparison window.
- UI-003: a connection indicator reflects the real connection.
- UI-010: no slogans or taglines inside the product.
- UI-011: no implementation leakage.
- UI-012: no emoji as labels or icons.
- UI-024: color never carries meaning alone.

## Changes in Detail

1. **Connection status** (`app.js`, `views.clj`, `app.css`, `en-US.edn`).
   - `app.js` replaced `window.miniforge` with a new object. That dropped
     the `t` function `i18n.js` had put there, so every `t` call from
     `app.js` threw, including the status update and every toast. `app.js`
     now merges its API into the existing object.
   - The status has three states, each the socket's real one: connecting
     (an attempt is open), connected, and disconnected (waiting for the next
     attempt). The server renders "Connecting…", which is true before
     `app.js` runs. `onerror` no longer sets a state; the close event that
     follows it does.
   - The dot is static, with the text beside it: warning color while
     connecting, success when connected, error when disconnected.
   - Catalog: adds `ws/status-connecting`. "Disconnected, retrying" replaces
     "Disconnected". Removes `layout/ws-connected`, `ws/status-reconnecting`
     and `ws/status-error`.
2. **Event ticker removed.** It began with two hardcoded items, then
   appended raw event ids such as `agent/chunk · implement` with emoji, and
   CSS hid it below 1400px. Feeding it only real events was the other
   option. Removal is simpler, and a real-event ticker would add nothing.
   Workflow start, phase, completion and failure events already raise
   toasts. The workflow views show the same events in context. Removes
   `event-item` and `event-banner`
   (`views.clj`), `updateEventBanner` (`app.js`), the ticker's CSS and two
   catalog keys. The `.event-item` rule stays, because the workflow event
   list uses it.
3. **Trend arrows removed** (`views/dashboard.clj`,
   `components/primitives.clj`, `app.css`). Each arrow came from whether
   the current count was above zero. No earlier snapshot exists, so there
   is no window to name. The cards keep their counts and links. The
   `stat-card` `:trend` option and the `.stat-trend` rules go with their
   only caller.
4. **Copy** (`en-US.edn`, views).
   - The tagline under the logo is gone, with its catalog key and styles.
   - Share, Theme, Refresh and Save view, and the filter chip menu, lose
     their emoji or symbol prefixes and use sentence case.
   - The fleet, workflows, evidence and control-plane empty states lose
     their emoji or `§` icon. Each keeps its heading, body and actions.
   - "AI Risk Analysis" becomes "PR train risk". `compute-risk-analysis`
     is a fixed heuristic over blocking PRs, CI failures and train size,
     not a model.
5. **Review All PRs removed** (`views/fleet.clj`). It opened an alert. No
   route or fleet action runs PR review, so the button, its three catalog
   keys and its `cheshire` require are removed.
6. **Control-plane colors** (`views/control_plane.clj`). Need Attention
   was always warning-colored and Decisions always info-colored, even at 0.
   Each now takes its color only while its count is above zero.
7. **Unused files deleted.** No page links `public/css/design-system.css`.
   `public/index.html` is not served, because the server serves only
   `/css/`, `/js/` and `/img/`. It also references `/js/main.js`, which
   does not exist.

## Testing Plan

1. New and updated tests:
   - `views-test`: the status starts as Connecting…, with no Connected
     label. The shell has no ticker or sample activity. Stat cards show
     their counts with no trend arrow. The banner has no tagline and plain
     button labels. The risk panel is titled "PR train risk". The evidence
     empty state has no icon.
   - `fleet-test`: the empty state keeps its heading and actions with no
     emoji. This replaces an assertion that the 🚂 was present.
   - `fleet-view-test`: no Review All PRs button and no `alert(`.
   - `workflows-test`: the empty state is text only.
   - `control-plane-test`: the empty state has no emoji. Zero counts carry
     no status class, and nonzero counts do.
2. All web-dashboard test namespaces pass on the `:dev:test` classpath:
   347 tests and 1144 assertions, up from 340 and 1107 on `main`.
3. In Chromium, the status reads Connecting… at load, Connected once the
   socket opens, and "Disconnected, retrying" after the server stops.
4. Screenshots at 1440×900 of six pages in Light, Dark and High contrast
   showed no page errors.
5. `bb pre-commit` passed before every commit.

## Deployment Plan

None. These are static assets and SSR markup.

## Related Issues/PRs

1. Follows miniforge-ai/miniforge#2699, the brand theme
   (`2026-12-08-claude-miniforge-ux-review-6rhttj-dashboard-brand.md`).
2. Standard: `foundations/ui-restraint.mdc` (dewey 060).

## Checklist

- [x] No hardcoded or sample status remains in the page shell
- [x] The connection label follows the socket, with a static dot
- [x] No trend is shown without a comparison window
- [x] No tagline, emoji label or uppercase string remains in the catalog
- [x] No button stands in for an action that does not exist
- [x] Tests that asserted removed content now assert its absence
