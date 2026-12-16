<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(core): authenticate workflow run identities

## Overview

The workflow identity component implements the v1 signing contract for a trusted controller.

## Motivation

The runner needs to distinguish the admitted workflow from mutable resume options and checkpoint data.

## Changes in Detail

Expose the existing strict canonical bytes in runtime signing. Check closed claims, recovery links
and runtime classes. A local identity allows only the worktree class.

## Testing Plan

Check dropped fields, extra fields, malformed digests, mode changes and invalid recovery links.
Check the signed fixture from the design against the v1 encoding.

## Deployment Plan

Package the component with Core. A controller must supply trusted key custody, authenticate the
subject and reserve the run before publishing the identity. These functions alone cannot grant execution.

## Related Issues/PRs

Implements the identity layer from #2859. The interim resume check landed in #2980.

## Checklist

- [x] Preserve lossless encoding and reject malformed text.
- [x] Check required claims and local isolation.
