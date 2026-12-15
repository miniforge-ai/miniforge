<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): report failed attempts after publication

## Overview

Check the final ledger entry for the active attempt after deploying the catalog.

## Motivation

A failed implementation previously left a green workflow and a skipped comparison.

## Changes in detail

Use the cycle ID and the persisted outcome. An unrelated past failure cannot fail a later turn.

## Testing plan

Check the workflow ordering and replay failed, missing, idle and successful outcomes.

## Deployment plan

The next scheduled or manual run picks up the check. The enable flag stays unchanged.

## Related work

Base branch is `main`. Independent workflow fix for #2604.

## Checklist

- [ ] Verify CI and resolve review threads on the current head.
