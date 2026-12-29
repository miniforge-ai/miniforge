<!-- Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0. -->
# docs: specify checkpointed repair evidence

## Overview

Define the N2 source, admission, replay, disclosure and authority boundaries. Keep N14 activations stateless and N15
experiments unchanged.

## Product decision

The product owner requested episodic memory for Miniforge agents across
retries, phase transitions and recovery. The decision carries forward
[N14](../../specs/normative/N14-shared-deliberation-workspace.md)'s separation
of evidence from permission. Remembering an observation grants no authority
to act. The owner prioritized showing operational value in Miniforge and
keeping controlled trials, baselines and negative results separate from
[N15](../../specs/normative/N15-collective-cognition-harness.md).

The 32 retained observations, three displayed observations and 512-character
limit are proposed engineering bounds for this local trial. The decision
does not authorize deployment, governed disclosure or a shared schema change.

## Motivation

The latest verification can replace an earlier result. A restart can also
erase the difference between a completed attempt and an unavailable check.

## Changes in Detail

Specification layer. Base main.
See [N2D.RM](../../specs/normative/N2-delta-repair-memory.md) for the contract.

## Testing Plan

Check the index against the amendment. Compare the scope with N2 recovery, N10 and N12.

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
