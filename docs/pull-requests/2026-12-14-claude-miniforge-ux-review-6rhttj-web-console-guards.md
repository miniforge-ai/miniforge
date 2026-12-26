<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): confirm Merge Next by name, show pending requests and readable errors

## Overview

Two web console controls broke the JavaScript rules the earlier console
PRs listed as remaining.

- Merge Next moved a PR to merging with no question and no word of which
  PR (JS-007, BSEC-004). It now names that PR and asks first. The server
  acts only while that PR is still next.
- No control showed that its request was in flight, and a second click
  sent it again (JS-006). The console's request buttons now show a
  pending state until the request settles.
- A refused workflow command lost the reason. With operator login
  unconfigured, Pause showed "HTTP 401" instead of the setup guidance.
  Failure toasts now read every error shape the server sends.

This PR follows #2920, the ES module PR
(`2026-12-13-claude-miniforge-ux-review-6rhttj-web-console-esm.md`).
It replaces #2922, which Copilot's review sent back with three findings;
commits 4 and 5 fix them.

## Layer

Presentation: the web dashboard's train action handler, views and
scripts.

## Depends on

PR #2931, now merged, which makes every `pr-train` update atomic and
adds `(merge-next manager train-id expected-pr)`.

## Motivation

`standards/miniforge/languages/javascript.mdc` (dewey 250):

- JS-006: a browser-triggered request shows idle, pending, success and
  failure.
- JS-007: a destructive action needs confirmation scaled to its blast
  radius.

`frameworks/browser-security.mdc` BSEC-004 asks a high-risk action to show
what it affects before it runs.

`pr-train/merge-next` moves the first PR in `:train/ready-to-merge` from
approved to merging. From merging a PR can only become merged or failed,
so the operator cannot take the step back from the console. The button
said "Merge Next" and nothing else.

## Changes in Detail

### Commit 1: Merge Next names its PR and acts only on it

- `views/fleet.clj`: `merge-next-control` renders Merge Next for the first
  ready PR. The button carries `data-pr-number` and a `data-confirm`
  question from `:fleet/merge-next-confirm`. The question names the
  repository, number and title, and says what follows. With no ready PR,
  the detail shows `:fleet/merge-next-none-ready` instead of the button.
- `state/trains.clj`: `execute-train-action!` and `train-action!` take
  `expected-pr`. Merge Next calls `pr-train/merge-next` only when
  `expected-pr` equals the first PR of `pr-train/get-ready-to-merge`, the
  list `merge-next` itself reads. Otherwise the result is nil.
- `server/handlers.clj`: `handle-api-train-action` reads `pr-number`. A
  Merge Next request without it, or with a PR that is no longer next,
  answers `{"success": false}`.
- `app.js`: confirmation is one mechanism. `dispatchAction` asks the
  control's `data-confirm` question before running its action.
  `trainAction` sends `pr-number` when the button has one.
- `views/workflows.clj`: Cancel carries `data-confirm` from
  `:workflow/cancel-confirm`. The special case in `workflowCommand` is
  gone. Pause and Resume still do not ask.

The dashboard is the only caller of `/api/train/action`, so the server
requires `pr-number` for Merge Next rather than accepting its absence.

### Commit 2: a pending state for request buttons

- `app.js`: `whilePending` takes a control and its request. Until the
  request settles, the control is disabled, has `aria-busy="true"`, and
  reads `:status/working` ("Working…"). It then gets its label back.
  Success and failure are the toasts that already followed.
- Train actions, workflow commands and the four fleet repository buttons
  use it. Their functions now return their request promise.
  `trainAction` reads the button label before it changes, for its toast.
- `app.css`: `.btn[aria-busy="true"]` shows the progress cursor. Nothing
  animates (UI-025).

### Commit 3: one reader for error bodies

The server sends errors in three shapes. An anomaly is
`{error: {code, message}}`. The operator-auth 401 is
`{error: "authentication-required", message}`. The fleet and train
endpoints send `{error: "..."}`.

`postWorkflowCommand` read only `error.message`, so the auth 401 showed
"HTTP 401". `apiErrorMessage` read `message`, then `error`, so an anomaly
would have shown "[object Object]". `apiErrorMessage` now takes
`message`, then `error.message`, then a string `error`, then the
fallback. `postWorkflowCommand` uses it.

### Commit 4: one atomic check and mark

`execute-train-action!` checked that the confirmed PR was next, then
called the two-argument `merge-next`. Two requests confirming PR 12 could
both pass the check; the second then found 13 next and marked it. It now
calls `(pr-train/merge-next mgr tid expected-pr)`, which checks and marks
in one update.

### Commit 5: pending across refreshes, refresh after refusal

- `whilePending` keys each request by its control's data attributes,
  less `data-confirm`. A second request under a key in flight does not
  start. After each htmx swap, any control with that key shows the
  pending state, so a copy a refresh rendered cannot send again.
- `trainAction` refreshes the panel whether the action applied or not.
  The train detail does not poll, so after a refused Merge Next it kept
  naming a PR that was no longer next.
- The request functions reach `whilePending` uncalled, so it can refuse
  before a request starts.

### New UI elements (UI-030)

- The Merge Next confirmation tells the operator which PR becomes
  merging, and that the step cannot be undone from the console.
- `.train-action-hint` tells the operator why a train has no Merge Next:
  no PR is ready.
- The "Working…" label tells the operator a request is in flight and
  that clicking again will not send it twice.

### Behaviour changes

- Merge Next asks first. A refused or stale request changes nothing,
  shows the failure toast and refreshes the panel, which then names the
  current next PR.
- A train with no ready PR shows a line instead of Merge Next.
- `/api/train/action` with `action=merge-next` needs `pr-number`.
- Request buttons are disabled while their request runs, including
  copies a panel refresh renders meanwhile.
- A workflow command refused for lack of an operator session shows the
  server's guidance instead of "HTTP 401".

### Stratum lint

`state/trains.clj` (10 layers) and `views/workflows.clj` (6) exceed the
layer budget (SL003). The base has the same counts. Commit 1 ran with
`MINIFORGE_STRATUM_BUDGET_MODE=warn`; commit 2 needed no override.

## Testing Plan

### Automated

- Web-dashboard suite, 27 namespaces through the shared runner. Base:
  361 tests, 1207 assertions. This branch, on main after #2931: 365
  tests, 1323 assertions, 0 failures. The `pr-train` suite, 12
  namespaces: 72 tests, 692 assertions, 0 failures.
- `bb pre-commit` passed before each commit. Commit budgets were 147,
  48, 8, 82 and 68 lines. Commit 4 touches `state/trains.clj` and ran in
  warn mode too.
- `bb pr-budget` against main: 279 of 600 lines.

New and changed tests:

- `merge-next-marks-only-the-confirmed-pr-test` (state, real manager):
  the confirmed PR is marked; another PR or none marks nothing.
- `concurrent-merge-next-marks-the-confirmed-pr-once-test`: eight
  requests confirming PR 12 at once mark it once and leave 13 unmarked,
  in each of 50 runs. With commit 1's separate check, 13 was marked too
  in 45 of 50.
- `merge-next-reads-the-confirmed-pr-number` (handler): `pr-number`
  reaches `pr-train`, and a request without it fails.
- `irreversible-actions-ask-first` (views): Merge Next carries the PR
  number and the catalog question for that PR. With no ready PR there is
  no button and the hint shows. Cancel carries its question; Pause does
  not.
- `train-detail-view-actions-test` gives its train a ready PR, since
  Merge Next no longer renders without one.

With the server check removed, the two server tests fail 5 assertions.
With `fleet.clj` and `workflows.clj` from the base, the view test fails
4 assertions.

### Browser

A Playwright script loaded train and workflow pages rendered by the real
views, with the module graph from this branch:

- The Merge Next dialog read: Mark acme/app#12 "Wire "actions"" as
  merging? It can then only be marked merged or failed.
- Dismissing it sent nothing.
- Accepting it posted `action=merge-next&pr-number=12`. While the reply
  was held, the button read "Working…", was disabled and had
  `aria-busy="true"`.
- A success reply showed "Train updated: Merge Next". A refusal showed
  "Error: Train action not applied". Both left the button enabled with
  its label.
- Pause posted without a dialog, read "Working…", then "Pause" again.
  Cancel asked; dismissing it sent nothing.
- No page errors.

A third script held a Merge Next request, refreshed the panel, clicked
the fresh copy of the button with `disabled` cleared, then refused the
request:

| | #2922 | This branch |
|---|---|---|
| Copy after the refresh | "Merge Next", enabled | "Working…", disabled, busy |
| Requests sent | 2 | 1 |
| Panel refreshes after the refusal | 0 | 1 |

A second script answered each request with each error shape. Pause
showed the auth guidance for the 401, "Unknown command" for an anomaly,
and "HTTP 500" for an empty body. Merge Next showed the auth guidance and
a string `error`. With commit 2's `app.js`, the 401 on Pause showed
"Intervention request failed: HTTP 401".

## Deployment Plan

No migration or configuration change. Ship with the next dashboard
release. A page loaded before the release posts Merge Next without
`pr-number`, which the server refuses; a reload fixes it.

## Related Issues/PRs

- Rules: `languages/javascript.mdc` (250) JS-006 and JS-007,
  `frameworks/browser-security.mdc` BSEC-004,
  `foundations/ui-restraint.mdc` UI-025 and UI-030.
- Follows #2920, the ES module PR, now merged.
- Replaces #2922; builds on #2931, now merged.

## What remains

- The confirmation puts a PR title, which anyone who opens a PR writes,
  into a catalog message. `messages/t` substitutes one parameter at a
  time, so a value holding a later parameter's placeholder is replaced
  too. Here `title` comes last and stays literal. A queued `messages` PR
  substitutes in one pass.
- `htmx-ws.js` is loaded, but no markup uses `ws-connect`.
- The `hx-trigger` expression and UI-013 each have a queued PR.

## Checklist

- [x] Merge Next names its PR; pr-train checks and marks it in one update
- [x] One confirmation mechanism: `data-confirm`
- [x] Request buttons show a pending state
- [x] Failure toasts read every server error shape
- [x] Each commit under 200 reportable lines; PR under 600
- [x] `bb pre-commit` passed before each commit
- [x] Web-dashboard suite green
- [x] Browser check of confirm, pending, success and refusal
