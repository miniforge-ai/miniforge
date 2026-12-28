<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-runner): recover hosted native Codex sessions and renew credentials

## Overview

A trusted supervisor can reattach to an admitted, still-live hosted placement after a process restart. The worker
controller uses the pinned placement storage for submission identity, turn reservations, process references and session
results. The existing local worker controller continues to use its in-memory record.

## Motivation

A lost launch response or runner process must not produce another native submission. The pinned Codex CLI also needs a
current workload bearer for each new turn, while a long-running turn may need its existing bearer extended before
expiry.

## Changes in detail

- Serialize worker operations across controllers and publish the submission/turn record before dispatch and the
  process/session reference before returning success. Recover an interrupted journal publication using the publication
  fence and its retained revision. A pending launch is reconciled against the original environment before any retry.
- Expose `resume-placement!` for a trusted supervisor with the original plan and pending placement handoff. It checks
  the original lease, configuration and launch authorization. The supervisor remains responsible for business acceptance
  and verified cleanup.
- Enable between-turn resume for the hosted, credential-supplied Codex profile pinned to CLI 0.177.3. The CLI receives
  an explicit UUID and the governed model settings on each turn. Local Codex keeps its existing capability declaration.
- Issue a fresh short-lived bearer before each native launch and retain its digest in the placement handoff. A trusted
  supervisor can extend a still-live bearer with `:renew-credential!` using the credential of the reconciled active turn
  or an explicit retained digest after recovery. Renewal rechecks the original lease, launch, spend
  grant and placement and cannot resurrect expiry or revocation. Cleanup closes issuance and withdraws every retained
  credential before settling.
- Keep prompt text and bearer values outside the worker journal. Usage is still observed from the native stream and cost
  is unknown when unreported.

## Testing plan

- Run the agent-worker, environment-backed runner, worker-model, HTTP gateway, environment and job-service test suites,
  including existing JobRunner conformance.
- Exercise independent supervisor recovery, lost acknowledgement, interrupted journal publication, matching and changed
  plan, credential extension and rotation, native resume arguments, retained token withdrawal and cleanup.
- The native command construction is checked against the installed Codex CLI 0.177.3. The fixture suite uses a fake
  environment/provider. Actual Nitro and provider qualification remains tracked by #2510 and its parent.

## Deployment plan

The hosted runner remains opt-in. A trusted supervisor must retain the admitted plan, call the recovery port for a
pending attached placement, schedule renewal before bearer expiry when a turn is still active, and complete verified
cleanup. This PR does not add a service restart scheduler or qualify the hosted isolation boundary on AWS.

## Related issues and PRs

- #2510
- #3090
- #2439

## Checklist

- [x] Durable worker submission and turn recovery
- [x] Credential renewal and cleanup
- [x] Hosted native resume command and capability
- [x] Local regression fixtures
- [ ] Real Nitro/native provider qualification (tracked separately)
