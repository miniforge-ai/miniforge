<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow) Verify each delegated DAG task before releasing dependents

## Overview

Add a Class 1 internal EDN entry point for a qualified controller with an authenticated task graph.

## Motivation

A parent workflow can delegate work without granting unlimited access to its runtimes or branches.
Each dependent needs the exact commits and results of its predecessors.

## Changes in Detail

Validate the resolved graph, pinned parent and backend before scheduling. Reuse the DAG scheduler
and governed sub-workflow builder. Bind the generated definition, private task input, merge parents
and child UUID in the admission. Pin the UUID, branch and pushed commit of every predecessor.
Verify the completion and published work before releasing an edge.
Return the verified child UUIDs by task.

## Testing Plan

Use a native parent, delegated children and separate signed journals. Exercise a multi-parent merge
followed by a single-parent task,
missing and cyclic dependencies, wrong definitions, conflicting results and unpublished work.

## Deployment Plan

Require a trusted final graph and an independent live delegation check on every child launch.
Only use qualified runtimes with grant checks and protected evidence. Leave combined host landing
and unqualified deployments closed.

## Related Issues/PRs

Follows #3661 and the signed chain checks under N1 section 2.34 and N2 sections 8.2 and 13 of #2859.

## Checklist

- [x] Allocate a distinct identity per delegated task.
- [x] Use verified predecessor commits.
- [x] Refuse ambiguous results before downstream work.
