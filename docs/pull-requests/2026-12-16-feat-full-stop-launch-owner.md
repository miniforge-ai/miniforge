<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(file-durability): hold publication exclusion through launch

## Overview

The trusted process starting a request holds a lock across the final record read and synchronous handoff. The worker
still performs only fixed storage operations. This infrastructure change builds on main after #3079.

## Motivation

A separate read before launch lets a stop or ownership transfer commit between the two. A lock held only by a child
process would also disappear if the child died while the caller was still about to launch.

## Changes in detail

The existing lock file has separate byte ranges for reading and launching. Reservations and compare-and-write operations
need both ranges. A contending writer returns busy, never a false acknowledgment. The process rejects a second
local launch, even for another run or root, before opening a descriptor whose close might release the first lock.
This is a nonblocking refusal, not a queue. The slot covers only the guarded read and synchronous handoff.

A separate read-only system Perl probe asks the kernel which process holds each required range on the original device
and inode. It requires an exact parent PID, range, and write lock before admission. A substituted descriptor, unknown
lock layout, missing probe or indeterminate result refuses dispatch. Supported layouts are 64-bit Darwin and Linux
x86-64 and AArch64. The probe uses an empty environment and never locks or changes the file.

Before first publication, the worker records the original lock device and inode in a protected, create-only receipt.
The launch owner and storage workers independently check this binding. A temporary replacement cannot let a writer
commit on a different inode while the original lock is held, even if the original pathname is restored before launch.
An existing record cannot establish a new trusted binding from its current lock pathname. Unbound legacy records
remain readable and can be stopped by checksum comparison. Neither operation creates a receipt. Registration and
guarded launches refuse until explicit offline migration. All writers must use the new protocol before enabling
guarded dispatch. The store must protect the receipt and authority history from rollback.

Keep writers offline during an upgrade. Inventory every controller, recovery worker and maintenance process
with publication access, drain in-flight work and verify each installed writer uses both lock ranges and the
original binding. Do not resume publication with mixed or unknown versions. If a rollback would reintroduce
an old writer, first disable guarded dispatch and drain all launches. This PR does not perform a rollout or
migrate existing records.

The maintainer confirmed no deployed run-fence writers under their control on 2026-12-18.
Independent installations must inventory their own writers. The release template includes a warning
even when generated notes are omitted, with a link to the [upgrade checklist](../../CHANGELOG.md#durable-run-fence-upgrades).
The [Darwin](https://github.com/miniforge-ai/miniforge/actions/runs/50207823419/job/154844619782)
and [Linux ARM64](https://github.com/miniforge-ai/miniforge/actions/runs/50207823419/job/154844620103)
jobs passed on the preceding implementation commit. The final head still requires its own checks.

The guard requires a live qualified root and the existing protected lock. It returns the callback result or an anomaly.
The callback must validate the record and start at most one request. It must leave response handling outside the guard.
This does not authorize a workload, change storage qualification, or report a successful stop.

The retained authority budget allows up to 10 seconds for process startup and the verified ready frame before
any request is sent. Sending, receiving, exit and EOF still share 5 seconds, with 1 second for cleanup. Callers
without a startup budget keep their original single deadline. A timeout is never permission to retry a write.

## Testing plan

Exercise independent record workers during and after a guarded read on Babashka and Java 21. Check that missing records,
released roots and reentrant launches never reach the callback. Substitute the lock across both read and publication,
restore it before the launch check and verify neither the stale callback nor the competing write can succeed.
Move the held lock to a different run ID during the callback. Verify no second descriptor opens and an independent
writer remains busy after the path is restored, then succeeds once the guard exits.

The native Linux ARM64 job runs the guard suite on Java 21 and Babashka against independent workers.
Check both runtime architectures and the nonempty test summaries alongside the existing Linux x86-64 and
four Darwin runs. A passing runner checks lock behavior, not deployment storage or writer inventory.
