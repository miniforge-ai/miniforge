<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(catalog): replan an expired unpublished attempt on current main

## Overview

Allow a manual dispatch with `fresh_after_id` to plan a new experiment after an expired worker failure.

## Motivation

The Aider attempt expired before the prompt transport fix. Replaying its archived request would use an old baseline.

## Changes in detail

Require a completed run without a PR, an eligible current assessment and an available daily slot. Select only that card
and preserve the earlier attempt. The regular turn and immutable retry remain separate.

## Testing plan

Check refusal paths, both checkpoints, revision matching and the dispatch input. Rehearse selection on the December 8 ledger.

## Deployment plan

Leave recurring implementation disabled. Before dispatch, ensure the state and factory publishers sign every commit.
Recheck the assessment against the new baseline.

## Related work

Base branch is `main`. Follow-up to #2604. Use the prompt and outcome fixes before running the pilot.

## Checklist

- [ ] Verify CI and resolve review threads on the current head.
