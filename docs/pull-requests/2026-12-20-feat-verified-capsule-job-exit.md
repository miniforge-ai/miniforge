<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Verify the signed Job and its sibling Pods

## Overview

Add read-only shutdown evidence for one N11 §4.4 Kubernetes task capsule.

## Motivation

A terminal Job alone can mask an outstanding Pod. The signed original
Pod alone says nothing about its siblings.

## Changes in detail

The trusted controller must retain the complete set of Pod UIDs independently.
It must read the Job before and after one fresh, unfiltered namespace PodList.
Use the first and only page. Do not accept caller-supplied snapshots.
Verify the signed identity against the original Pod in that list.
Require exact inventory, current controller ownership and complete container
exits. Reject a changed Job or contradictory controller counts.

The result contains only identity and observed revisions. It cannot prove
that a provider returned a fresh unfiltered snapshot or retained all history.
It grants no permission and does not establish full containment, egress
isolation, credential revocation or safe restart.

## Testing plan

Exercise successful and failed Jobs, surviving and missing siblings,
duplicate exits, ambiguous ownership, stale identities and partial lists.
Require Babashka, Java 21, hosted CI and both reviews.

## Deployment plan

No cluster operations or runtime enablement. Keep this disconnected until
the trusted reader and protected inventory meet those prerequisites.
An absent Job or missing terminal evidence leaves shutdown unconfirmed.

## Related PRs

Stacked on #3176. Retarget to main after that PR lands and rerun the gates.

## Checklist

- [x] Separate observed exits from authority and containment
- [ ] Verify hosted checks and both reviews on the final head
