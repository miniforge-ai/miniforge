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
still need the entire file. A contending writer returns busy, never a false acknowledgment. The process rejects a second
local launch before opening a descriptor whose close might release the first lock.

A separate read-only system Perl probe asks the kernel which process holds the launch range on the original device
and inode. It requires an exact parent PID, range, and write lock before admission. A substituted descriptor, unknown
lock layout, missing probe or indeterminate result refuses dispatch. Supported layouts are 64-bit Darwin and Linux
x86-64 and AArch64. The probe uses an empty environment and never locks or changes the file.

The guard requires a live qualified root and the existing protected lock. It returns the callback result or an anomaly.
The callback must validate the record and start at most one request. It must leave response handling outside the guard.
This does not authorize a workload, change storage qualification, or report a successful stop.

## Testing plan

Exercise independent record workers during and after a guarded read on Babashka and Java 21. Check that missing records,
released roots and reentrant launches never reach the callback.
