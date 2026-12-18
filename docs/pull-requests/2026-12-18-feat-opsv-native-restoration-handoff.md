<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): release restoration admission before observing Kubernetes

## Overview

Use the replica handoff for governed restoration of the original baseline.
Keep the existing public synchronous provider contract intact.

## Motivation

A pending restoration must count as unsettled recovery without blocking
durable stop publication. Preparation may outlive the independent recovery
grant or the policy that approved it.

## Changes in detail

At the application layer, recheck the exact recovery context and stored
grant after request preparation. Hold admission only through the transport
start. Keep response observation and cleanup inside recovery accounting.
Ordinary cancellation does not itself authorize or forbid recovery.

## Testing plan

Exercise expiry, revocation and changed policy during request preparation.
Verify admission has returned before observation, stop reports unsettled
work during observation, and synchronous provider callers still receive
the final result. All Kubernetes requests use test doubles.

Before the change all three authority changes allowed a PATCH and the observer
ran inside admission (seven failed assertions). The revised accounting,
restoration execution and public provider suites passed on Babashka and
Java 21, each with 24 tests and 726 assertions.

## Deployment plan

No rollout or live experiment. This does not enable new recovery actions
or certify that the baseline has been restored.

## Related issues and PRs

Base branch: `feat/opsv-native-replica-handoff`. Depends on
[#3065](https://github.com/miniforge-ai/miniforge/pull/3065) for the
shared launch and authorization checks.

## Checklist

- [x] Verify both local runtimes and the public provider contract.
- [ ] Check the final head against main, CI and both reviews.
