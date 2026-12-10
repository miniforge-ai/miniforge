<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Fix Kubernetes leases that start from zero nodes

## Overview

A Kubernetes runtime profile can opt into scale-from-zero. A successful, empty node list then allows the provider
to submit the pod that will ask the autoscaler for capacity.

## Motivation

An autoscaling workload pool can have no nodes while idle. Requiring a matching node before submitting the pod
leaves the first lease unable to start.

## Changes in detail

The operator can set `:runtime/allow-scale-from-zero?` to `true` on a runtime profile with a nonempty node
selector. The provider still checks API health, the named RuntimeClass and the selected node list. A failed list
fails preflight. The pod keeps its RuntimeClass, selector and tolerations and must become ready within the
configured timeout.

## Verification

The provider tests cover zero nodes with the setting on and off, failed node reads, and missing or unscoped
runtime settings. In a disposable EKS Auto Mode test, a lease reached the Nitro RuntimeClass from zero nodes.
Releasing the lease removed its namespace and the pool returned to zero nodes and node claims. Incompatible
placement returned a bounded failure and the lease controller confirmed cleanup.

## Deployment plan

Enable the setting in the operator-owned runtime profile for an autoscaling pool. Keep the existing node
selector and any pool taint toleration. The pod spec and existing lease profile hashes stay the same.

## Related issues and PRs

- [MiniForge #2507](https://github.com/miniforge-ai/miniforge/issues/2507) tracks native runtime qualification.
- [MiniForge #2710](https://github.com/miniforge-ai/miniforge/pull/2710) added exact taint tolerations.
