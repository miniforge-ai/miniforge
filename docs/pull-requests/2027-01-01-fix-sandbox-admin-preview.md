<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(sandbox): require a separate grant for portal preview links

## Overview

Limit [N16 preview links](../../specs/normative/N16-sandbox.md) to a
dedicated HTTPS host. API surface class 2.

## Motivation

An active preview record could point back to administration or send a
browser to an unrelated site. A stale environment could retain a link.

## Changes in Detail

The authenticated session may supply a fresh grant for an environment
and preview pair. Require the exact root URL of that approved origin.
Hide links on stale observations, expired leases and withdrawn access.
Keep the preview state and withdrawal controls visible.

## Testing Plan

Exercise absent and mismatched grants, invalid hosts, paths, URL
parameters, expired access and successful withdrawal. Run portal tests,
opt-in isolation, Polylith, lint and the repository test plan.

## Deployment Plan

Without grants the portal displays no preview links. Keep publication
off until a trusted host can verify current grants and the preview
service enforces audience, revocation and expiry at use time.
Before rollback, withdraw previews and suppress URLs in the service.
An earlier portal could link to an unverified URL.

## Related Issues/PRs

Part of #3168. Related to #2513 and #3162.
