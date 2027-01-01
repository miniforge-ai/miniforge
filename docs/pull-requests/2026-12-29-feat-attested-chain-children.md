<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow) Require delegated child admission and verified chain results

## Overview

Add a Class 1 internal EDN entry point for sequential chains in a qualified controller.

## Motivation

The child UUID and status cannot prove which workflow ran or which inputs it used.
Each downstream step needs verified results.

## Changes in Detail

Check the invocation before retaining the chain. Require an exact version at each step.
Bind the chain snapshot, step, upstream and child UUIDs and resolved input in a digest.
Keep the input out of the start intent. The controller must use the delegated launcher.
Verify the protected admission, intent and terminal receipt before asking the host to
validate the output against evidence. Refuse uncertain handoffs and mismatched results.

## Testing Plan

Use native parent and child ownership, independent signed journals and a current chain stream.
Check that only verified results feed downstream bindings. Change the intent, owner, receipt,
version and output identity and withdraw authorization. Check the existing chain suites.

## Deployment Plan

Require protected policy, storage and custody. The controller checks live parent authority
and enforces exact versions, input constraints, grants and capsules.
It retains the delegated start and validates completion history and output provenance.
Keep unqualified deployments closed.

## Related Issues/PRs

Implements the sequential chain part of #2859 using #3661, #3096 and #3097.

## Checklist

- [x] Keep the legacy loader and runner outside the signed path.
- [x] Require a separate child identity for every step.
- [x] Refuse downstream execution after an uncertain child result.
