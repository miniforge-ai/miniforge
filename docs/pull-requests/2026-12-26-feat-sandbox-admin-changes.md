<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Change environments from the admin portal

## Overview

The last change that adds the Sandbox admin portal, after the list, detail and launch pages.
An operator can reset, clone, share, withdraw and release an environment, and cancel an operation.

## Motivation

Each of these can cost money, end access or destroy data.
The operator must see what will change first, and a lost reply must never cause the change twice.

## Changes in Detail

- Confirm each action on its own page. Release also needs the environment's name typed.
- Send the revision and lease the operator reviewed. Refuse a changed environment instead of adopting its new lease.
- Keep one request key per confirmation, so a repeated release shows the first one's operation.

What each new control is for:

1. The buttons on an environment are the actions the service lists for this caller.
2. "Keep as is" leaves a confirmation without changing anything.
3. "Cancel operation" appears while the service says the operation can still be cancelled.

## Testing Plan

Drive each action over an in-memory service that keeps the N5 rules for keys, revisions, leases and scope.
Cover a changed lease, a lost reply, a repeated release, malformed forms and actions the service does not list.
Complete the flows by keyboard in a browser at desktop width, and the forms at 390 pixels.

The real API does not exist yet, so nothing here is tested against it.

## Deployment Plan

Nothing serves this handler yet. The Sandbox service mounts it and supplies the session.
Only the opt-in project includes the component.

## Related Issues/PRs

Follows the launch pages. Part of [the admin client](https://github.com/miniforge-ai/miniforge/issues/3168), which
implements [N16 section 6](../../specs/normative/N16-sandbox.md). It uses the
[N5 Sandbox delta](../../specs/normative/N5-delta-sandbox.md).

## Checklist

- [x] Reset and release need confirmation. Clone leaves the original unchanged.
- [x] A repeated request takes effect once.
- [ ] Run against the real API when the service lands.
