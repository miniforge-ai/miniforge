<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Check parent authority throughout child admission

## Overview

Launch a distinct workflow under a delegation from its current parent attempt.

## Motivation

A fresh identity alone cannot prove that the parent still controls the work.
N2 section 8.2 also requires the child to preserve isolation and respect the scope of delegation.

## Changes in Detail

Use the protected controller to select the parent for the authenticated actor and child UUID.
Verify admission, current native ownership and both stop flags before admitting the child.
Keep the same tenant, principal, authority root, mode, isolation, constraints and policy.
Allow a subset of the parent's runtime classes.

Apply these checks alongside ordinary start authorization.
Require one atomic consumption of the delegation and start permission for this child subject.
Retain both owners with the signed receipt. Recheck authority after preparation and before synchronous submission.

## Testing Plan

Use test custody, a local journal and native authority. Reject substituted owners, unsupported modes,
broader runtime access, missing ports, unqualified controllers and policy changes.
Exercise parent stop and ownership transfer during child preparation.
Check that lost confirmation and revoked permission prevent handoff.

## Deployment Plan

Only a protected controller that holds parent exclusion and enforces live delegated grants can install this interface.
The host must bind all later work to that lineage. This change keeps unqualified targets closed.

## Related Issues/PRs

Implements the child admission part of #2859 using #3191 and #3324.

## Checklist

- [x] Verify the parent without nesting launch turns.
- [x] Require a distinct signed identity and confirmed receipt for the child.
