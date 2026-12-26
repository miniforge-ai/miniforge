<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(agent-environment): use a complete provider for namespace-key refusal

## Overview

Replace a partial protocol implementation in the namespace-key preflight test.

## Motivation

The fixture omitted eight required provider methods. The behavior under
test is missing key withdrawal, not missing ordinary environment operations.

## Changes in detail

Wrap an advertising fake with the existing counting environment provider.
It implements the full environment contract but not key withdrawal.
Assert that preflight rejects the request without probing the provider.

## Testing plan

Run the namespace-key tests on Java 21 and lint with the protocol loaded.
Babashka cannot load the existing Java NIO interruption exception fixtures.

## Deployment plan

Test only. No change to provider behavior or cluster configuration.

## Related issues and PRs

Base: main. The warning surfaced during the #3065 merge checks.

## Checklist

- [x] Java 21: 20 tests, 127 assertions. Lint: no warnings or errors.
- [ ] Pass CI and both reviews.
