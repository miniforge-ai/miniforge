<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Authorize a full stop for one verified workflow run

## Overview

A host can check a full-stop request against the current operator session,
workflow identity, access policy and signed approval. This change does not
execute a stop.

## Motivation

N8 §3.5 requires permission for this run. A cancellation grant or a signed
historical workflow definition cannot authorize containment.

## Changes in detail

- Authenticate the operator before looking up workflow or approval records.
- Match the workflow UUID and identity digest against the host's signed record.
- Check the independent approval against the exact action and current N4 access.
- Enforce the run scope, time window, MFA rule, session expiry and approval deadline.
- Count distinct eligible approvers and apply the policy's self-approval rule.

## Testing plan

Run the policy and boundary suites under Babashka and the JVM. Cover a valid
decision, malformed input, replay against a different target, altered evidence,
expired access, insufficient votes and unavailable host services.

## Deployment plan

There is no new command or provider operation. Keep the host ports private.
The host must check current evidence at use time. It must never cache the
result as a grant. Durable fencing, audit and containment need separate wiring.

## Related PRs

PR #3085 orders launch and stop. #3119 tracks the active attempt. Neither confers
operator authority.

## Checklist

- [ ] Confirm CI and both Copilot reviews on the final commit.
- [ ] Resolve review threads and verify the signed head before merge.
