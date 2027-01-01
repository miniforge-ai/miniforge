<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox): honor service discovery in the admin portal

## Overview

Apply [N5 discovery](../../specs/normative/N5-delta-sandbox.md) to portal
navigation, controls and dispatch. API surface class 1.

## Motivation

A service can expose inspection without release. The portal discarded
the operation list. It could show unsupported controls and submit an old
form after a target change.

## Changes in Detail

Require the v1 API, event version 1.0, reference IDs and advertised
operations. Intersect environment controls with the service offer and
require a status page for accepted changes. Bind forms to target, tenant
and operator across retries. The service still checks every permission.

Pages keep read-only information visible. Refresh reloads navigation
when links or identity IDs change. Unsupported reads stop before any
object lookup. A paused form preserves the original key and fields.
An explicit retry checks support again before dispatch.

## Testing Plan

Exercise partial offers, incompatible versions, service changes, denied
actions, target changes, lost responses and cancellation. Run native
lint, the browser module syntax check, Polylith and repository tests.

## Deployment Plan

Deploy with an N5 service that returns the discovery fields. Reload open
forms after upgrading. Forms opened before the upgrade lack a target
and will be refused. Roll back the portal and its assets together.

## Related Issues/PRs

Part of #3168. Related to #3162 and #3167.
