<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(qualification): require complete fixture inventories per scope

## Overview

The cluster gate requires every expected check in every configured scope.
A supplied check can still fail or remain unrun.

## Motivation

A partial fixture could pass the inventory row while an omitted check appeared as unrun.
Discarding the entire fixture would hide failures that it did report.

## Changes in Detail

After checking scope keys, membership, uniqueness and outcomes, the gate compares each
scope's result count with the suite size. Individual rows still use the valid observations
from partial fixtures. An explicit unrun outcome counts toward coverage.

## Testing Plan

Run `ai.miniforge.hosting-target.qualification-test` and the project integration suite.
Omit each refusal and egress check in one of two scopes. Check invalid input, explicit
unrun, retained failures and redaction.

## Deployment Plan

Use the updated qualification command on the next owner-run check. This change only
covers cluster confinement and egress. Full host qualification remains in [#2734](https://github.com/miniforge-ai/miniforge/issues/2734).

## Related Issues/PRs

See [#3152](https://github.com/miniforge-ai/miniforge/issues/3152) for inventory coverage.

Base branch is `main`. No prerequisite PRs.

## Checklist

- [x] Exercise the synthetic happy path and negative controls.
- [x] Check that the report omits raw fixture details.
