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

## Testing plan

Run the local project integration tests with a synthetic runner and check the
public qualification report. The target owner supplies the live deployment.

## Deployment plan

No product deployment changes. Run on the target owner's machine against
its disposable environment and governed transport. Retain the other live
qualification rows in #2510 and #2734.
