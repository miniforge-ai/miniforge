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

The controller signs an identity and verifies it against the expected run, tenant, authority root
and protected digest. Record verification rebuilds the binding from the expected owner, kind, ID
and actual content. Callers must validate the record schema before signing and supply the expected
scope independently on read. The evidence adapter must check its outer seals separately.

## Testing Plan

Check dropped fields, extra fields, malformed digests, mode changes and invalid recovery links.
Reproduce both published digests and HMACs from the v1 identity and event fixtures.
Check wrong keys, subject substitution, changed content, extra fields and stale generations.

## Deployment Plan

Package the component with Core. A controller must supply trusted key custody, authenticate the
subject and reserve the run before publishing the identity. These functions alone cannot grant execution.

## Related Issues/PRs

Implements the identity layer from #2859. The interim resume check landed in #2980.

## Checklist

- [x] Preserve lossless encoding and reject malformed text.
- [x] Check required claims and local isolation.
