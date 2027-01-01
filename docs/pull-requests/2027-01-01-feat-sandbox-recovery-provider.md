<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Reconstruct the Orders provider for recovery

## Overview

An internal local worker can restore the provider profile from a
retained Orders installation after the placement approval expires.
This API surface class 1 change exposes no command or route.

## Motivation

The launch profile includes generated services and their PROBE_DIGEST.
Using the input settings alone loses both. Another launch approval
cannot establish recovery authority.

## Changes in Detail

The runtime reopens the signed installation for the original tenant,
target, run, operation, environment and first generation. It confirms
the credential on disk and uses the launch installation logic to
recreate the services with the retained verifier. It disables namespace
submission, checks the original recovery binding and rechecks the
credential under the fence. A separate controller decision remains
necessary for recovery.

## Testing Plan

Exercise a real local file store, generated credentials and a simulated
Kubernetes runner. Expire launch approval. Confirm the exact service
profile and binding, a conclusive observation and no create. Refuse
an unlocked caller, changed inputs, a missing pin, transport drift,
overlapping directories and wrapped directory read failures.

## Deployment Plan

Enable no service automatically. Use a trusted host with separate
protected flat POSIX directories for credentials and transient
transport files. Keep ancestors, mounts and endpoint trust stable.
The transport directory must be private to the host and PID namespace.
Keep it out of backups. Do not accept provider settings from clients.

Before recovery independently authenticate the retained admission basis,
review input and settings, cluster UUID, transport hash and original
reservation binding. Under the same recovery fence call
`orders-runtime/recovery-provider!` with the trusted configuration,
basis, review and binding. Supply the original pinned installation,
credential directory, target, tenant, transport directory and endpoint
trust callback. Keep trust valid throughout each call. A missing
result or an exception leaves recovery pending.

The returned provider is for a trusted controller only. The submission
guard prevents another namespace allocation. It does not confer
permission to use other provider operations. Reauthorize the actor,
grant, request, generation and binding for observation and independently
authorize cleanup. Recovered state grants no workload access.

For rollback stop worker dispatch and preserve the ledger, installation,
transport pin and recovery debt. Restore the previous worker only after
outstanding claims settle under independent authority.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Orders worker](https://github.com/miniforge-ai/miniforge/pull/3803)
- [Guarded provider](https://github.com/miniforge-ai/miniforge/pull/3827)

## Checklist

- [x] Keep deployment opt-in and preserve existing credentials.
- [x] Include independent refusal and restart checks.
- [x] Document recovery authority and rollback.
