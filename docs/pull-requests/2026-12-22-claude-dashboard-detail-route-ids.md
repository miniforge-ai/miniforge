<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): detail routes read the whole id after their prefix

## Overview

Six detail routes in the dashboard server cut the request path one character
past the end of their prefix, so each handler got its id without the first
character. The routes now cut at `(count "<prefix>")`, the form the archive
route in the same `cond` already uses.

## Motivation

`/api/evidence/` is 14 characters long, and the route cut at 15.
`/api/artifacts/`, `/api/listeners/` and `/api/approvals/` are 15 characters
long, and their routes cut at 16. A request for `/api/evidence/bundle-t`
reached `handle-api-evidence-detail` as `undle-t`.

The evidence view builds its links as `(str "/api/evidence/" bundle-id)`, so
every evidence link in the dashboard asked for the wrong id. The
handler tests call the handlers directly, which skips routing, so no test saw
the cut.

The policy judge in a dogfood run flagged these offsets as magic numbers and
noted that each one drops the id's first character; counting the prefixes
confirmed it. A request for exactly the prefix, such as
`DELETE /api/listeners/`, used to throw out of `subs`; its handler now gets an
empty id.

## Changes in detail

| File | Change |
|------|--------|
| `components/web-dashboard/src/ai/miniforge/web_dashboard/server.clj` | Evidence detail, artifact detail and provenance, listener annotate and deregister, and approval sign and get cut the path at `(count "<prefix>")` instead of 15 or 16 |
| `components/web-dashboard/test/ai/miniforge/web_dashboard/server/detail_routes_test.clj` | New: drives the assembled handler with a logged-in session through all seven requests and checks the id each handler receives |
| `components/web-dashboard/test/ai/miniforge/web_dashboard/server/fixtures.clj` | New: the operator dashboard state, request body and login cookie that both handler-level test files use, with the operator's credentials as named constants so the configured user and the login form cannot drift apart |
| `components/web-dashboard/test/ai/miniforge/web_dashboard/server/control_gate_test.clj` | Uses the shared fixtures instead of its own copies; stratum lint renumbered its forms, moving `train-action-is-post-only` into Layer 0 |

The `/api/workflow/` route cuts at 14, which is its prefix's length, and the
archive route already counts its prefix. Neither changes.

## Testing plan

- `detail-routes-test`, `control-gate-test` and `auth-test`: 13 tests, 53
  assertions, 0 failures.
- With the server change reverted, `detail-routes-test` fails on all 7
  requests, each handler receiving its id without the first character
  (`f-7` for `wf-7`).
- The web-dashboard component suite: 371 tests, 1368 assertions, 0 failures,
  both before and after the helpers moved to `server/fixtures.clj`.
- clj-kondo reports 0 errors and 0 warnings on the changed files, and stratum
  lint passes on each.

## Deployment plan

No migration. Evidence, artifact, listener and approval requests that used
to miss their record now find it.

## Related

- The run that surfaced this was building the control-plane dashboard views
  from `work/control-plane-completion.spec.edn`.

## Checklist

- [x] Tests ship with the code (rule 716)
- [x] Commit under 200 reportable lines; PR under 600
- [x] Stratum lint and clj-kondo clean on the changed files
