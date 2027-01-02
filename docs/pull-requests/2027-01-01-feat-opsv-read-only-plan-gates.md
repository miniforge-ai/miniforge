<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): preview the six gates without issuing a decision

## Overview

Add an internal class 1 planning API for N5 §2.3.3 and N7 §§5.2 and 8.
It returns the existing pack assessment and advisory checks against one
host policy revision. It cannot authorize an experiment or an actuation.

## Motivation

The workflow signs a decision and publishes gate events. A planning query
must explain the same gates without doing either, and cannot claim that
runtime evidence already exists.

## Changes in Detail

Use the existing PLAN assessment, policy contract, gate registry and
result projection. The host supplies the policy separately. Provide only
the computed pack hash as evidence. Do not pass a workflow, event stream,
caller verdict or preexisting evidence to the checks. Return remediation
actions, reasons and summaries without exporting evaluator internals.

## Testing Plan

Compare all six results with runtime checks on identical planning evidence.
Reject missing or malformed host policy and invalid input. Inject evidence,
verdicts and event streams and check that no signature or event is produced.
Refuse an excessive blast radius without exposing the host's limits.

## Deployment Plan

No CLI activation, discovery, authorization or provider interaction. The
operator command still needs service resolution and trusted configuration.

## Related Issues/PRs

Builds on the [pack assessment](2026-12-14-feat-opsv-plan-foundation.md).

## Checklist

- [ ] Verify both runtimes and the standards review.
- [ ] Pass hosted CI and both current-head reviews.
