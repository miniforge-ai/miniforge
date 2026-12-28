<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow-identity) Authenticate checkpoint generations

## Overview

Add a class 1 Core API for the protected controller to bind a checkpoint manifest and check a selected generation.

## Motivation

A valid historical signature cannot establish which checkpoint is current. A path cannot establish file contents.

## Changes in Detail

Use format 2 so the legacy format 1 reader refuses an attested manifest. Reject undeclared fields.
Bind the producing attempt, generation, specification and exact snapshot, phase and workspace bytes.
Compare the signed manifest with a digest and generation supplied independently by the controller.

## Testing Plan

Change each file, substitute an older signed manifest, alter the owner and remove a phase.

## Deployment Plan

The controller must retain the committed reference outside checkpoint storage and enforce lock and ownership checks.
Verification alone grants no execution authority.

## Related Issues/PRs

Based on main. Implements the manifest contract in #2859 using #3077.

## Checklist

- [x] Keep the current generation independent of mutable files.
- [x] Preserve the original producer.
