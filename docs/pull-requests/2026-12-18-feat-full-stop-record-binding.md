<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# feat: Verify whole-file ownership for run records

## Overview

Storage prerequisite for #3085. Keep the existing Java whole-file lock in each
isolated record worker. Verify which file the kernel locked before trusting a
record read or publication. This change does not admit workloads.

## Motivation

Opening a replacement file and restoring the original name can fool pathname
checks. A busy lock alone cannot identify its owner. Worker startup on a cold
runtime also needs its own limit before submitting a request.

## Changes in Detail

A separate read-only Perl observer checks the protected file, device, inode,
exclusive whole-file range and parent PID. It never acquires a lock. It accepts
only known 64-bit Darwin and Linux x86-64 or ARM64 layouts. Unknown results fail
closed. Keeping the observer out of the owner process avoids releasing POSIX
locks by closing another descriptor there.

The first publisher stores the original identity before creating a reservation.
A later worker must match it. An existing unbound record stays readable and
can receive a checksum-checked stop, but registration cannot manufacture proof.
The store must protect receipts and authority history against rollback.

The retained authority adapter bounds startup through readiness at 10 seconds,
then exchange at 5 seconds and cleanup at 1 second. Other callers keep the
original shared deadline unless they specify a startup budget.

## Testing Plan

Exercise real independent processes on Java 21 and Babashka. Check absent,
partial and whole-file locks, replacement files, legacy stops, deadlines,
cleanup and the unchanged storage protection cases. Run the Darwin matrix
with a 45-minute limit and native Linux ARM64 lock tests alongside x86 CI.
Runner evidence does not qualify a deployment store.

## Deployment Plan

Follow the [offline upgrade checklist](../../CHANGELOG.md#durable-run-fence-upgrades).
The maintainer reported no active writers under their control. Independent
installations must inventory and drain their own writers. Do not mix versions,
automatically migrate old records or roll back a live store.

## Related Issues/PRs

Base: main. The launch coordinator in #3085 depends on this storage layer.

## Checklist

- [x] Verify real worker protection on both local runtimes.
- [ ] Require current-head CI and both Copilot reviews before merge.
