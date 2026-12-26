<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment): retain the originally created workload UID

## Overview

Record the Kubernetes workload UID with the environment returned by successful provisioning and stored for duplicate
acquisition. This supplies the original workload identity needed by N11 §4.4.

## Motivation

An environment UID identifies the cluster and namespace. Another Pod can occupy the same name within that namespace.
Reading its UID at shutdown cannot establish which Pod the controller created.

## Changes in detail

Match the Pod create result against its submitted manifest, including the namespace controller reference, placement
and all requested labels. Missing or contradictory evidence leaves the optional UID absent. Neither a later readiness
read nor recovery of a namespace UID supplies it. Existing providers continue to work without this field.

This receipt alone does not authorize termination. Containment still requires independent current ownership checks,
UID preconditions, isolation and verification of actual termination. No live cluster changes are made here.

## Testing plan

Use the scripted Kubernetes provider to exercise correct and mismatched create responses. Exercise the controller
ledger through duplicate acquire and recovered namespace cases on both Babashka and Java 21.
