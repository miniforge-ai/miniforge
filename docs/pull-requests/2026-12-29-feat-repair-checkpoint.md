<!-- Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0. -->
# Checkpoint opt-in repair memory and deliver it to local implementers

## Overview

Keep a local agent's recent observations across retries, phase redirects
and recovery. The implementer can see what happened between two denials.
The record cannot grant an action or settle an uncertain effect.

## Motivation

The latest verify result can overwrite a real finding with a judge
outage. After recovery, an agent can lose even the earlier denial.
Preserve the selected checkpoint prefix without treating a previous
implementation as proof of a fix.

## Changes in Detail

API surface class 1 (internal EDN). Wire the workflow lifecycle to the
phase projection and the existing implementer task. Record once per
result. Restore through the existing machine snapshot store. Store at most
32 observations and offer at most three, within 512 characters. The
implementer checks the complete request before each model turn.

### Local host opt-in

A trusted local host passes a function as `:repair-memory/read?` in the
runner options. Supplying it enables recording even when a particular read
is denied. Omit it to stop collecting and disclosing new observations.
Existing snapshots remain subject to normal retention.

The callback receives `:attempt`, `:purpose`, `:destination` and `:scope`.
Match the current attempt, the repair purpose and implementer destination,
and verify the scope against the host's live access policy. Scope contains
origin, workflow, version, task, tenant, principal and the ordered file
scope digest when present. Only literal true admits a read. Reinstall
the policy when resuming. The reader is never serialized.

For named local DAG children the parent host must separately supply
`:repair-memory/task-read?` and authorize the child's own attempt and
scope. Each child starts empty. Parent rows and parent read decisions
stay with the parent. Governed recall stays disabled.

## Testing Plan

Exercise the real runner, a retry, a verify redirect, disk recovery and
a revoked reader. Check mixed gate findings from policy conversion through
prompt rendering. Run the paired prompt and uncertain-effect probes in
`eval/repair-memory`. Preserve the initial file-scope tie and the scripted
positive control. Model outcomes live separately in the research repository.

## Deployment Plan

Keep both options absent by default. No CLI, controller or blackboard
enablement. The two local agent pilots did not establish a repair advantage
over minimal labels. Leave authorization, fencing and reconciliation intact.

## Related Issues/PRs

[N2D.RM](../../specs/normative/N2-delta-repair-memory.md), #3635, #3681,
PR #3731, #3733 and #3734. The separate studies are recorded in
[miniforge-research](https://github.com/miniforge-ai/miniforge-research/tree/main/episodic).

## Checklist

- [x] Keep collection and disclosure opt-in.
- [x] Test restoration with allowed and denied readers.
- [x] Verify authority and current gate evidence independently.
