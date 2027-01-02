<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(resource-cleanup): release resources when exception causes form a cycle

## Overview

API surface class 1: an in-process failure handler receives the original
Java throwable. No wire, evidence or storage formats change.

## Motivation

A Java exception can point back to an earlier cause. Slingshot 0.12.2
searches for structured data before it runs a catch handler. With no
structured wrapper in the cycle this never reaches cleanup.

## Changes in Detail

Catch the original throwable before inspecting causes. Keep classification
and suppression in the existing cycle-aware functions. Pass successful
values through, including nil, false and returned throwables. Do not catch
errors thrown by the handler.

The cleanup component no longer needs Slingshot. Rule 211 permits class
catches in a component without that dependency. Exercise actual Slingshot
wrappers at the project integration boundary.

## Testing Plan

Bound both positions of a cyclic failure. Check identity, release count,
suppression and interrupt restoration. Run on Java 21 and Babashka.

## Deployment Plan

No migration, cluster access, timeout or authority change.

## Related Issues/PRs

Required by [Native publication and settlement](https://github.com/miniforge-ai/miniforge/pull/3856).

## Checklist

- [ ] Check both runtimes and the project integration.
- [ ] Verify the standards and component boundary.
- [ ] Pass CI and two current-head reviews.
