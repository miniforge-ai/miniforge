<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Read the expected Kubernetes profile for local inventory

## Overview

Expose the expected namespace profile through the class 1 Kubernetes
provider interface. The lookup reads the configured provider locally.

## Motivation

An inventory check needs an independent expectation for the namespace
annotation. Trusting a value copied from the observed namespace would
let an unexpected service configuration pass the comparison.

## Changes in Detail

Use the same hash function as provisioning, including the configured
services and their probe settings. Return nil for invalid settings, a
different provider or an unmapped isolation level. Keep the existing
namespace annotation and provider protocol unchanged.

## Testing Plan

Compare the result with the namespace manifest submitted during a
scripted provision. Vary the service configuration, remove the context
and try an unmapped isolation level. Check that lookup calls no runner.

## Deployment Plan

Use the provider built from the trusted installation with its final
service configuration. Compare against an independent namespace read.
Verify the target, workload identity and live limits separately.
On rollback, withhold the inventory verdict for missing expectations.
Existing namespaces and leases require no migration.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Runtime inventory](https://github.com/miniforge-ai/miniforge/pull/3618)

## Checklist

- [x] Keep the hash format unchanged.
- [x] Check both valid and invalid provider inputs.
