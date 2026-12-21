<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Establish the first attempt for a retained workflow

## Overview

The trusted controller checks the signed admission and live policy before binding a new workflow to run authority.

## Motivation

A workload must never supply the identity, mode or root used to establish its own authority.

## Changes in Detail

Load the admission in the controller, verify the independently expected subject and require a live authorization.
Register that exact digest and take first ownership only from the unowned state.
Never acknowledge a missing, stopped or superseded attempt.

## Testing Plan

Check normal acquisition, replay, full stop and refusal before storage effects.

## Deployment Plan

The host must qualify protected storage, enforce policy and hold exclusion throughout admission.
The caller still needs durable start publication and live dispatch checks.

## Related Issues/PRs

Class 1. Based on main. Builds on #3077 and #3140 under #2859.

## Checklist

- [x] Keep custody and root capabilities inside the controller.
- [x] Do not grant dispatch authority from historical evidence.
