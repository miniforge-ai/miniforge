<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Distinguish a refused launch from an uncertain provider response

## Overview

Give provider adapters a separate diagnostic when they know they did not
submit a request. Keep the existing outcome and message for an uncertain start.

## Motivation

An operator needs to know when to reconcile a possible external change.
A refusal before submission leaves no change to reconcile.

## Changes in detail

- Accept an optional third message in the provider diagnostics constructor.
- Use it for a refused handoff. Keep the original fallback for existing callers.
- Preserve the unknown outcome when an invocation can have reached a provider.

## Testing plan

Run the provider handoff and dispatch tests on Babashka and the JVM. Contrast
a declined start with a thrown start. Reject an explicit nil diagnostic.

## Deployment plan

Existing two-message adapters need no migration. No provider calls or
configuration changes are required.

## Related PRs

PR #3065 consumes the new diagnostic at the Kubernetes transport boundary.

## Checklist

- [ ] Confirm CI and both reviews on the final commit.
- [ ] Resolve outstanding comments and verify the signed head before merge.
