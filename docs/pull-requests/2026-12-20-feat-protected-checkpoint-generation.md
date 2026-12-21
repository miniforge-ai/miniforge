<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow-identity) Track protected checkpoint generations

## Overview

Use the controller ledger to select a committed manifest independently of the checkpoint directory.

## Motivation

A prior checkpoint may still authenticate. An interruption between manifest publication and
durable controller acknowledgment must prevent silent fallback.

## Changes in Detail

Compare the controller's prior selection, reserve a pending generation and invoke the host's
atomic writer. Require a verified readback before committing the reference. Reopen only the
selected generation with its original producer and return authenticated copies of the bytes.

## Testing Plan

Use the local ledger fixture with real admission and signing. Simulate an interrupted write,
changed readback, stale publication, replaced admission and rollback of the checkpoint files.

## Deployment Plan

The qualified host must serialize publication and recovery under the checkpoint lock,
authenticate physical locations and enforce live authority. A pending publication requires
separate reconciliation. No deployment qualifies through this API alone.

## Related Issues/PRs

Based on main. Depends on #3096 and #3183 under #2859.

## Checklist

- [x] Preserve admission and the producing owner independently of mutable files.
- [x] Refuse pending generations before restoring data.
