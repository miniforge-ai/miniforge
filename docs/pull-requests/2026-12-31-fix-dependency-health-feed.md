<!--
  Title: Miniforge.ai
  Subtitle: An agentic SDLC / fleet-control platform
  Author: Christopher Lester
  Line: Founder, Miniforge.ai (project)
  Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
-->

# fix(agent): Feed classified failures and verified probes into dependency health

## Overview

Spec runs now populate the operator stream’s dependency table through the
existing reliability engine and attached supervisory component.

## Motivation

The metrics store holds SLI history. Each dependency incident counts once. Replaying the
store into a rolling state would count the same outage on each cycle.

## Changes in Detail

The feed validates the event’s bounded taxonomy. The runner separately
reports successful Claude and Codex health probes. A projection event,
a generic success and a skipped preflight never supply recovery evidence.
The store serializes context cycles and acknowledges the exact input ids
after engine commit, before later work. Appends continue during the cycle.
The feed runs in one process. The manager still receives budgets alone.

## Testing Plan

Run the CLI dependency-health and meta-loop-feed tests and the agent feed,
subscriber and context-cycle tests. Verify production publication, concurrent
cycles, interruption, mid-cycle arrival, failed compute and retry. Compare
operator events with the table on a separate stream. Check that the emitted
projection contains no private diagnostic text.
Check a failure after the engine commits and verify the incident counts once.

## Deployment Plan

Merge into main after [terminal attribution](https://github.com/miniforge-ai/miniforge/pull/3751)
and [probe ordering](https://github.com/miniforge-ai/miniforge/pull/3759).
Observe the operator table on a supervised run. Revert this feed first if counts drift. The manager remains budget-only.

## Related Issues/PRs

[PR #3633](https://github.com/miniforge-ai/miniforge/pull/3633) identified the missing feed.

## Checklist

- [x] Check the feed against the classifier and engine contracts.
- [x] Confirm the manager still evaluates budgets alone.
