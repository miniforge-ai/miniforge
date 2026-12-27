<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): keep the original comparison commit in repair prompts

## Overview

Give the planner and implementer the original comparison commit on every
pass. The worker can then distinguish its own changes from the baseline
when a gate sends it back for repairs.

## Motivation

The [AgentTrace pilot](https://github.com/miniforge-ai/miniforge/actions/runs/51873023806/job/160374687299)
started on `b6214ad`. After the first implementation, a repair pass
identified its own checkpoint `04d50cbe` as the baseline. It observed
the new behavior there and concluded that the gap was already closed.
The worker later passed 25,200 tests but still had seven open standards
findings. No implementation PR opened.

## Changes in detail

- Validate the baseline as a full commit ID before the worker fetches it.
- Require a placeholder in the EDN template. Fill it from the attempt
  record before appending untrusted evidence.
- Keep branch planning independent of worker inputs. Preserve the existing
  gate feedback, proposal checks, comparison receipts and merge policy.

## Testing plan

The new prompt test failed four assertions on the original implementation.
The revised planning and execution suites passed 35 tests with 174
assertions in Babashka. They cover fresh and retried requests, a conflicting
candidate, missing guidance, invalid commits and the rendered repair prompt.

I also loaded the pilot request and rendered the normalized task locally.
The original commit and a sample gate finding both reached the implementer.
This checks the prompt. Only the factory can establish that a candidate
clears all gates.

## Deployment plan

Run the usual CI and review checks. After merge, confirm that the worker
uses the original commit during repair. Keep recurring implementation off
until the signed catalog records a verified adoption.

## Related issues and PRs

[#3414](https://github.com/miniforge-ai/miniforge/pull/3414) isolated
retry inputs from child processes. This change keeps the same boundary.

## Checklist

- [x] Reproduce the missing comparison commit and verify the repair text
- [ ] Verify factory review, independent comparisons and observed adoption
