<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(opsv): bind permanent apply and rollback proposals

## Overview

Require exact N10 permanent-policy bindings at journal admission. This is
an API surface class 1 (internal EDN) intent contract, not a grant issuer.

## Motivation

The reserved capability must not allow a partial, generic-deploy, or
misclassified rollback proposal to become an eligible transaction.

## Changes in detail

Bind the run, effect, candidate, policy, evidence bundle, verification
and rollback references and digests, target, resource preconditions,
payload, and declared postconditions digest. Rollback requires a
different original apply transaction ID. This check does not verify
retained evidence, obtain current authority, or call a provider.

## Testing plan

Verify complete intents stay fenced from legacy execution and rejected
intents never enter the journal on Babashka and Java 21.

## Deployment plan

Base: `main` after #3069. Issuance and execution remain off.

## Related issues and PRs

- Depends on [#3069: reserve permanent policy apply authority](https://github.com/miniforge-ai/miniforge/pull/3069)

## Checklist

- [ ] Verify both runtimes and normal local gates.
- [ ] Pass hosted CI and both reviews on the final target.
