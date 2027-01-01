<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-opsv): bound owned Pod observations to one deadline

## Overview

API surface class 1. Read the owned load Pod between two checks of the
original cluster and namespace. Share one deadline across all five GETs.

## Motivation

N7 §5.5 requires fresh proof of ownership before stop or cleanup. A matching
Pod on a different cluster or in a replacement namespace is not that proof.
A slow identity check must not give the Pod reader a new timeout.

## Changes in detail

Use the same root checks for absence and recovery. The retained baseline
identifies the roots. Read the durable creation record again before the Pod
request. Classify quiescence only for the recorded Pod. Discard the observation
if either root changes. Keep the existing timeout for standalone reads.

## Testing plan

Exercise the actual retained plan and creation record with simulated HTTP.
Check request order, deadline count, root replacement after a matching Pod,
absence, interruption, and cancellation of a pending read. Exercise expiry
before grant issuance in the consuming stop and cleanup tests in #2499.

## Deployment plan

No configuration change, provider mutation or grant. A successful observation
alone does not authorize recovery or establish that recovery is complete.

## Related issues and PRs

Prerequisite for [governed load stop and cleanup](https://github.com/miniforge-ai/miniforge/pull/2499).

## Checklist

- [ ] Verify the read boundary on Babashka and Java.
- [ ] Pass hosted checks and both reviews on the final head.
