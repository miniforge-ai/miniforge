<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(catalog): publish recommendation and adoption measurements

## Overview

Publish per-revision counts and denominators alongside each catalog projection.

## Motivation

A factory failure gives no evidence about the value of an idea. A model ranking alone cannot establish precision.

## Changes in detail

Separate product judgments, independently labeled recommendations, completed comparisons and observed merges. Preserve
attempts that predate the current assessment. Exclude interrupted processes and exit codes that disagree with
the reported assertion counts from the comparison denominator.

## Testing plan

Replay the published cohort and test empty cohorts, incomplete evidence and changed revisions.

## Deployment plan

The next projection emits an evaluation report without model calls.

## Related work

Base branch is `main`. Independent evaluation change for #2604.

## Checklist

- [ ] Verify CI and resolve review threads on the current head.
