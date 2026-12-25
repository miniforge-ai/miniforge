<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Check runtime selection against signed admission

## Overview

Filter executor candidates using a retained workflow identity before availability probing.
Check the acquired type again against the controller's selection and record the canonical class.

## Motivation

A preferred executor can be unavailable or outside the signed set. Probing a host fallback
or accepting a different class after acquisition violates N11 §10.3.

## Changes in Detail

Resolve the verified run from the protected admission store. Match the attempt, use canonical
runtime classes and enforce current policy on both sides of acquisition. Require an independent
provider observation and a confirmed evidence write before accepting the acquired class.

## Testing Plan

Exercise the five executor mappings, invalid modes, an unqualified controller, disallowed candidates,
preference order, stale owners, inconsistent observations and withdrawal after selection.

## Deployment Plan

Call only under live authority exclusion from the trusted controller. The host owns candidate order,
policy, provider verification, revocation and evidence storage. Leave unqualified deployments closed.
A selection or evidence entry never authorizes dispatch.

## Related Issues/PRs

Based on main. Follows #3096 and #3094 under #2859. Independent of OCI session provisioning.

## Checklist

- [x] Keep unknown and ineligible providers out of availability checks.
- [x] Require matching provider evidence before use.
