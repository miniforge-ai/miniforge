<!-- Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0. -->
# fix(policy-pack): preserve unavailable assessments per site

## Overview

Retain a boolean for unjudged semantic hits and detector errors through violation conversion. Existing gate outcomes and
unfinished-check classification remain intact.

## Motivation

The latest verification can replace an earlier result. A restart can also
erase the difference between a completed attempt and an unavailable check.

## Changes in Detail

Policy evidence layer. Land after feat/episodic-evidence in the repair-memory series.
See [N2D.RM](../../specs/normative/N2-delta-repair-memory.md) for the contract.

## Testing Plan

Run policy-pack detection tests, including mixed sites and detector failure.

## Deployment Plan

Merge in order after signed commits, review and CI. Keep live recall
disabled by default. No new controller or blackboard access is enabled.

## Related Issues/PRs

[Denial history #3609](https://github.com/miniforge-ai/miniforge/pull/3609)
and [prompt budget #3395](https://github.com/miniforge-ai/miniforge/pull/3395).

## Checklist

- [x] Inspect the local diff and isolate other sessions' work.
- [ ] Rerun JVM tests at the PR head and verify hooks, standards review and signed commits.
- [ ] Resolve review threads and confirm CI on the final head.
