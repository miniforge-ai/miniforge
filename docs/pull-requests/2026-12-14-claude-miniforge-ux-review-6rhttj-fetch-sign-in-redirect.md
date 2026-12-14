<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): send an expired session to sign in from fetch actions

## Overview

When an operator's session expires, the dashboard's own `fetch` actions
now open the login page, as htmx requests already do. Before, they showed
the raw error code `authentication-required` and stayed on a page whose
controls all failed.

## Motivation

With operator login on, `server/auth.clj` answers a request without a
valid session with a 401. Its `HX-Redirect` header names the login page,
with a `return-to` back to the current page. htmx follows that header
for its own requests, before it looks at the status.

`app.js` sends some actions with `fetch`, which ignores the header:

- `postJson`: Merge Next, Pause and Resume on a train, and the four fleet
  buttons.
- `postWorkflowCommand`: Pause, Resume and Cancel on a workflow.

Each showed a toast with the code `authentication-required` and nothing
else.

## Changes in Detail

- `app.js`: `signInOr(response, read)` follows a same-origin
  `HX-Redirect` on a 401 and returns a promise that never settles. The
  page is navigating, so no toast or pending-state reset follows. Any
  other response goes to `read`.
- `postJson` and `postWorkflowCommand` pass every response through
  `signInOr`.
- A target is followed only when it resolves to the page's own origin.
  `//host`, `/\host`, an absolute URL to another host and `javascript:`
  are not followed.

### CSS added

None.

### New UI elements (UI-030)

None.

### Behaviour changes

With login on and the session expired, a fetch action opens the login
page. With login off, the 401 carries no `HX-Redirect`, and the toast
names the credentials to configure, as before.

## Testing Plan

Headless Chromium against the rendered workflow and train pages, with
`POST /api/*` answered by a 401:

| Case | Workflow Pause | Merge Next |
|---|---|---|
| Expired session, base | Toast "authentication-required" | Toast "authentication-required" |
| Expired session, this branch | Login page | Login page |
| Login off, base and branch | Configure-credentials toast | Configure-credentials toast |
| Header `//elsewhere.example/login` | Not followed | Not followed |
| Header `/\elsewhere.example/login` | Not followed | Not followed |
| Header `https://elsewhere.example/login` | Not followed | Not followed |
| Header `javascript:alert(1)` | Not followed | Not followed |

- `node --input-type=module --check` passes for `app.js`.
- `bb pre-commit` passed. Commit budget: 19 lines.

No Clojure changed. The repository has no JavaScript unit-test harness,
so the browser check is the test.

## Deployment Plan

No migration or configuration change. Ship with the next dashboard
release.

## Related Issues/PRs

Follows #2947, the workflow refresh hold, which also changed `app.js`.

## Checklist

- [x] Fetch actions follow the login redirect on an expired session
- [x] Login-off behaviour unchanged
- [x] Off-origin targets not followed
- [x] Browser check on base and branch
- [x] `bb pre-commit` passed
