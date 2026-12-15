<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment): publish stored provision revocation

## Overview

Wire a trusted controller's provision grant writer to its lease
controller. Revoke the grant and attempt to stop its existing workloads
without waiting for a workload request.

## Motivation

Ordinary admissions already refuse revoked grants and withdraw a keyed
lease's authorization on confirmed denial. A running process may not make
another controller request. Recording the revocation alone is not
proof of stopped work.

## Changes in detail

The stored controller reads and revokes through one trusted grant
directory. It verifies the retained provision grant's owner and scope,
then commits the revocation before enforcing it on matching leases.
This is API surface class 1 (internal EDN). Valid broader provision
scopes remain revocable, but enforcement and reported targets stay
within the authenticated tenant. A retained namespace may be stopped
during release without replacing the release's cleanup intent.
The revocation fence is recorded with admission in the same ledger,
including for artifact export. If an earlier admission could dispatch
after a provider stop, a retry must confirm the stop once it has drained.
Enforcement fences each lease, withdraws its key, and attempts provider
stop even when withdrawal is uncertain. A claim rechecks authority
before sending provision. The result distinguishes a revocation fact
from confirmed stops; retries preserve the original fact.

## Testing plan

Use real, already-running local child processes behind the fake provider.
Verify the publisher causes both matching processes to exit without
another workload request and leaves an unrelated process running. Check
foreign callers, stale leases, acquire races, key withdrawal, and retry.
The local scenarios passed on Babashka and Java 21. The broader Java
suite also covers the Java-only interruption fixtures.

## Deployment plan

Base branch: `main`. Use the stored controller and invoke its revocation entry point from the
authorized host, not from a workload. The low-level store has no
automatic subscription. No live cluster was used. This is not N8 full
stop or signed workflow identity.

## Related issues and PRs

- [#2858: withdraw keys when admission sees confirmed denial](https://github.com/miniforge-ai/miniforge/pull/2858)
- [N8: control interface](../../specs/normative/N8-observability-control-interface.md)

## Checklist

- [x] Verify focused Java and Babashka tests.
- [ ] Pass normal commit checks.
- [ ] Require hosted CI and both Copilot reviews.
