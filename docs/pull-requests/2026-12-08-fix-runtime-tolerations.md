<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: place Kubernetes environments on tainted workload pools

## Overview

An operator can set `:runtime/tolerations` in a Kubernetes environment profile. Use it with the pool's node selector to
place workload pods on a pool reserved by a `NoSchedule` taint.

## Motivation

The environment provider can select a dedicated workload pool or RuntimeClass. Kubernetes still refuses a pod that
has no matching toleration for the selected pool's taint.

## Changes

Add exact `Equal` matches for `NoSchedule` taints to the emitted pod spec and bind the tolerations to the profile hash.
Existing settings keep their pod specifications and profile hashes. The order of equivalent tolerations has no effect on
the hash.

## Verification and deployment

Focused settings, manifest and profile tests cover successful placement configuration and rejection of wildcard
tolerations. A live test on two dedicated Nitro environments verified acquire, inspect, exec, copy and teardown on a
tainted AMD64 pool. Add the exact toleration to the operator-owned configuration for such a pool.

Native provider qualification is tracked in [MiniForge #2507](https://github.com/miniforge-ai/miniforge/issues/2507).
