<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Execute catalog experiments through the software factory

## Overview

Run one catalog improvement through Miniforge's existing SDLC workflow and persist its observed outcome.

## Motivation

Discovery needs an implementation path with durable ownership, review, and adoption evidence.

## Changes in Detail

Depends on #2579. Checkpoint an attempt before calling the factory, preserve its run identity, and reconcile the actual
produced pull request. Reuse OpenCode with OpenRouter, existing review repair, and governed merge machinery. Pin
execution to the claimed baseline. Publish one normally hooked commit whose tree matches the reviewed tree, without a
post-push amend. Preserve a head-bound adoption receipt before merging and retry review requests within a bounded
policy. Forward prepare-only options to the actual pipeline and disable child workflows for this bounded lane. Pin the
publication hook path so task-local Git configuration cannot disable repository checks. Require a surviving PR document
in the actual committed diff.

## Testing Plan

Verify cold state, checkpoint ordering, resumed PR ownership, review and CI gates, and failure retention. Run a real
hosted implementation and experiment. Sixty-six targeted tests with 226 assertions pass, including real Git hooks,
hook configuration override, pipeline option forwarding, immutable publication, and adoption receipts. Catalog provenance
survives spec normalization. Ambiguous PR creation remains active for branch reconciliation, and head-read errors retain
their original classification. Reject a mismatched source origin before claiming work, and verify the actual acquired
worktree head before agent execution. Definite failures checkpoint immediately; ambiguous publication remains active for
reconciliation, and interruptions propagate. Malformed receipts fail comparison without throwing.
The latest current-head Copilot overview must recommend approval; summary-only findings block adoption even when no
inline review thread was created.
Recommitted messages use the existing secret redactor. Reject an unexpected prepared branch before Git mutations and
require both variants to execute the same positive number of assertions.
The configured model reaches the shared client and its backend health probe, including the OpenCode model argument.

## Deployment Plan

The scheduled publication layer enables this command after its tests and review pass.
