<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Let catalog planning trace beyond assessment anchors

## Overview

Assessment citations identify evidence, not the complete set of files a change needs.
Catalog requests now let the planner discover that set within the existing publication policy.

## Motivation

Hosted attempt `6d9b21cd-d871-45ae-87fb-59ed8fe019aa` found a lint feedback gap beyond its single assessment anchor.
The generated intent treated that anchor as the exclusive edit scope, preventing implementation.

## Changes in Detail

Derive intent scope from the configured publication roots and explain the role of assessment paths in the request constraints.
The same nonempty scope supports the normal non-DAG review path.
Curator and reviewer share directory containment semantics, including the boundary before a sibling directory name.
Separate existing curator evidence helpers from pipeline dispatch to satisfy the enforced three-layer limit.
Keep the original curator entry points, schemas, dispatch object, and file-collection fallback behavior.
Keep the original assessment, citations, baseline, experiment, and publication restrictions.
The CLI base owns translation; agent owns scope matching. No component interface or dependency changes.

## Testing Plan

Run catalog plan tests and normal commit hooks.
The regression asserts that publication roots, rather than assessment citations, define intent scope.
Curator regression cases cover child files, trailing slashes, exact file scope, and unrelated sibling prefixes.
All 44 moved definitions were compared structurally; only scope containment changes behavior.
Focused curator, merge-resolution, reviewer-scope, and catalog-plan tests pass: 43 tests and 155 assertions.
The original dispatch entry point remains extensible through registered methods.

MINIFORGE_PR_BUDGET_OVERRIDE: Mechanical curator extraction preserves its public surface while enforcing three-layer
modules for the scope fix.

## Deployment Plan

Merge after current-head CI and Copilot review.
Keep recurring implementation disabled until a hosted end-to-end outcome is verified.

## Related Issues/PRs

Base branch: `main`. Depends on: none.
Separate worktree provisioning work makes pinned standards available to hosted agents.

## Checklist

- [x] Preserve publication restrictions and evidence.
- [ ] Verify tests and current-head review.
