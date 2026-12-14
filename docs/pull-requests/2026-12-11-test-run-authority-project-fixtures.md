<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(execution-grant): put run-authority filesystem scenarios in project tests

## Overview

Move the existing run-authority filesystem tests and their shared fixture
into the Miniforge project’s integration test tree. Namespaces and test logic
do not change. This is a test-only restructuring.

## Motivation

The scenarios create, modify and synchronize real POSIX files and contend
for locks. These are integration tests, not component unit tests. Moving
them also puts the cross-process transition test and its fixture on the same
integration classpath.

## Changes in Detail

- Keep names, assertions and fixtures unchanged.
- Use the existing discovery under `projects/miniforge/test`.

## Testing Plan

Confirm discovery and run the three project namespaces through the integration
classpath. Run the standard lint, Polylith, and CI checks before merging.

Source Babashka and Java 21 each passed 17 tests and 66 assertions.

## Deployment Plan

Base branch: `main`. No production changes or rollout.

## Related Issues/PRs

The original tests shipped in [#2530](https://github.com/miniforge-ai/miniforge/pull/2530).

## Checklist

- [x] Verify the relocated namespaces run from the project integration path.
- [ ] Check standards, CI, and both current-head Copilot reviews.
