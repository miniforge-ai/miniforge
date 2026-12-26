<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Launch an environment from the admin portal

## Overview

The third change that adds the Sandbox admin portal, after the list and the detail pages.
An operator can choose a definition, review the plan it resolves to and create the environment.
The next change adds reset, clone, preview, release and cancel.

## Motivation

Creating an environment costs money. The operator must see what they commit to first.
A lost reply must never create two environments.

## Changes in Detail

- Show the plan before creating: target, source revision, isolation, access, data, lifetime, limits, network, cost and
  pinned services.
- Withhold the create button when the target cannot supply the required isolation.
- Refuse a plan whose isolation, network, access or kind of data the page cannot name.
- Keep one request key per form. Offer to send the same request again when its reply is lost.
- Choose the create key before the plan is reviewed, so reviewing it again cannot create a second environment.
- Keep an unconfirmed request when the sign-in ends or access is refused. Offer it again with its original key.
- Send it again only for the account it was made from, because request keys are scoped to tenant and caller.
- Link the operation the service recorded for a failed request.
- Accept a change only from the portal's own Origin with the session's form token.
- Limit a form's size with `:form/max-bytes` in `portal.edn`.

What each new control is for:

1. Catalog lists the definitions a caller may launch. "Review plan" shows what one resolves to.
2. "Create environment" on the list opens the catalog. On a plan it starts that plan and opens its operation.
3. "Send again" repeats a request whose outcome is unknown, with its original key.

### Response fields

`responses.clj` states the fields these pages read from `GET /v1/definitions` and `POST /v1/plans`.
N5 does not define them, but it requires the plan screen to show the source revision and access.
The plan that `sandbox-definition` resolves today has no source revision, so the service must add one.
The plan accepts isolation `shared-kernel` or `dedicated-kernel`, network `none` or `restricted`, and access `private`.
`sandbox-definition` writes isolation as `isolation/shared-kernel`, so the service must send the plain name.
`operator` in `GET /v1/capabilities` now needs an `id`, because names may repeat.
The service in [#3167](https://github.com/miniforge-ai/miniforge/issues/3167) may choose others.

## Testing Plan

Drive the flow over an in-memory service that keeps the N5 rules for keys and scope.
Cover unavailable isolation, a changed plan, a repeated review, a recorded failure, malformed forms, a lost
reply, a second outage, a foreign Origin and a wrong token.
Complete the flow by keyboard in a browser at desktop width.

The real API does not exist yet, so nothing here is tested against it.

## Deployment Plan

Nothing serves this handler yet. The Sandbox service mounts it and supplies the session.
Only the opt-in project includes the component.

## Related Issues/PRs

Follows the detail pages. Part of [the admin client](https://github.com/miniforge-ai/miniforge/issues/3168), which
implements [N16 section 6](../../specs/normative/N16-sandbox.md). It uses the
[N5 Sandbox delta](../../specs/normative/N5-delta-sandbox.md).

## Checklist

- [x] Nothing is created before the plan is shown.
- [x] A repeated request takes effect once.
- [ ] Run against the real API when the service lands.
