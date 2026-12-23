<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): compose the opt-in hosted service

## Overview

Part of #2508. Compose a durable ledger, in-process runner, and HTTP listener
under the pinned opt-in project.

## Motivation

A trusted deployment needs to provide its identity policy, published workflows
and readiness evidence in one place.

## Changes in Detail

- Accept a trusted deployment's adapters and validated EDN transport settings.
- Stop admitting and claiming new jobs during shutdown, stop the HTTP listener,
  then drain the runner. Clean up the runner if listener startup fails.
- Read one bounded candidate page per recovery pass and reauthorize exact
  scoped admissions before enqueue.
- Apply both the deployment's write fence and the local shutdown fence.
- Exercise the actual composition with a fictional signed identity directory,
  in-process workflow and a disposable file ledger.

## Testing Plan

Run `bb test:integration` for the `job-service` integration project. Verify matching replay across a
service reopen, event cursor resume, rejected key conflicts and forged roles,
and denial for another principal and tenant. Confirm a completed execution
does not mark the application result accepted. The lifecycle tests stop the
service during a blocked readiness probe and recover a queued job after
write readiness returns. They also cover a refused deployment fence and
a recovery callback that outlasts shutdown.

## Deployment Plan

Run `clojure -M:serve <trusted-factory> <settings-path>` from the opt-in project.
The trusted deployment factory loads the identity, policy, workflow and
ownership providers from operator configuration. Provide a positive
recovery interval, page size, recovery shutdown deadline, and a trusted
bounded page source and reauthorization callback. Pin the factory and its
dependencies as part of the deployment. The test uses loopback and synthetic
authority and provides no cloud qualification evidence.

## Dependencies

- #2892 supplies the durable write fence.
- #2894 supplies exact scoped recovery for each candidate.
