<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): verify retained evidence for permanent policy intent

## Overview

Resolve the exact verification report and its linked verdict, measurements, published policy, and optional native
environment report in the workflow's evidence assembly.

## Motivation

A typed reference in a durable intent does not prove the named candidate passed verification. The read must fail if
material was substituted, was never acknowledged, or is no longer available.

## Changes in detail

Use the same lineage projection for publication and revalidation, and reread each pinned artifact instead of accepting
caller summaries. Return only the checked report reference. A successful read is not an authority decision, a
rollback-plan check, or an effect.

## Testing plan

Use native verification fixtures with real retained evidence; reject a different workflow, candidate, policy, report
digest, missing acknowledgement, and missing stored measurements. Run serially on both runtimes plus the normal
repository checks.

## Deployment plan

Stack on the typed policy-apply intent. This adds no issuer, provider call, or live experiment.
