<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-opsv): propagate critical verification and recovery failures

## Overview

API surface class 1: internal Clojure operations with EDN results.
Native publication and retained reads opt in on the calling thread.
Returned anomalies remain data. A thrown JVM error keeps its identity.
The artifact and transaction formats stay the same.

Preserve the original fatal error or cancellation at verification
and retained-proof boundaries.

## Motivation

A wrapper could turn an interruption into a routine unavailability
report and discard the interrupt flag. A structured exception could
hide an Error even when the adapter refused to catch an Error directly.

## Changes in Detail

Use the shared resource cleanup classifier on the original throwable
before reporting an ordinary failure. Restore interruption before
propagating it. Keep ordinary I/O and thrown data outcomes unchanged.
This change covers adapter calls, drift publication, preparation,
recovery plan reads and retained apply verification. It also covers
ownership, load absence, quiescence retention, environment comparison,
audit recording and publication. It does not change provider dispatch or
transaction settlement.

## Testing Plan

Check each boundary with a structured wrapper around a nested fatal
error, a wrapped interrupt, ordinary I/O and ordinary data. Confirm the
original throwable, restored flag and unchanged refusal type. Run
correlated drift tests alongside those cases.

## Deployment Plan

No provider requests, changes in authority or new configuration.

## Related Issues/PRs

Companion to [independently authorized recovery](https://github.com/miniforge-ai/miniforge/pull/3852).
N7 §5.5 and §6.3.

## Checklist

- [ ] Validate both runtimes and failure paths.
- [ ] Verify applicable standards and scope.
- [ ] Pass hosted CI and both current-head reviews.
