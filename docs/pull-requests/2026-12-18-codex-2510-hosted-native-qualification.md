<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(qualification): hosted native worker happy-path gate

## Overview and motivation

Provide the target owner a repeatable service-level native Codex fixture run
and sanitized qualification receipts for #2510. This is an opt-in project
harness based on main and has no prerequisite PRs.

## Changes in detail

See [the operator guide](../architecture/hosted-native-qualification.md).
Gate titles and criterion descriptions come from a local message catalog.

## Testing plan

The local project integration tests use the in-process JobRunner and a
synthetic target to exercise replay, negative evidence, timeout and cleanup
while checking the public qualification report. The hosted alias also loads
the existing native JobRunner alongside the scenario. The target owner
supplies the live deployment.

## Deployment plan

No product deployment changes. Run on the target owner's machine against
its disposable environment and governed transport. Retain the other live
qualification rows in #2510 and #2734.
