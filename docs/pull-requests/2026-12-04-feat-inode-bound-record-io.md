<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Bind fixed record operations to the retained directory

## Overview

Add a fixed internal storage worker for opaque run-record bytes.
It starts inside the directory selected by the native identity handshake.
It does not admit runs, interpret execution authority, or execute workloads.

## Motivation

Resolving a qualified path does not bind later filesystem operations to its inode.
The worker keeps record reads, locks, publication, and confirmation cwd-relative.
The public qualified-root adapter and kernel adoption remain separate changes.

## Changes in Detail

The bounded protocol accepts read, create-only reservation, and conditional write.
Paths use canonical UUIDs and a fixed layout, never caller-supplied filenames.
Requests and replies have closed schemas; bytes use Base64 and canonical-content checksums.
New records and locks are private, and directories reject unsafe existing access.
Record reads reject symlinks, multiple hard links, and unsafe ownership or permissions.
Publication forces file data and the relative directory ancestry.
A failed checksum comparison cannot reserve a previously unused UUID.

Each operation owns one worker process and one nonblocking OS lock.
This avoids same-process descriptors silently releasing POSIX locks.
Reject existing special files before opening a lock. Keep the check after open.
The native allowlist adds only this fixed entrypoint and preserves its duplex protocol.
The existing proof entrypoints retain their original stdio behavior.

## Testing Plan

The combined native packet passed 95 tests and 443 assertions in both JVM products.
After correcting a test-only public-interface type hint, both Babashka variants passed the same packet.
Deliberately removing request validation, reply validation, and retained-cwd binding triggered their expected failures
in all four runtimes.
Final shared-layout and temporary-file changes passed eleven tests and 75 assertions in each runtime.
All 22 changed namespace examples executed in each runtime.
Polylith composition and strict lint pass, with no namespace above three strata.

## Deployment Plan

No infrastructure changes or live experiments.
This internal worker is not a public storage-qualification or run-admission API.
Publish only after the parent storage proof has merged and all review gates pass.

## Related Issues/PRs

This follows #2606 and supports the held root-replacement regression in #2530.
It does not by itself close that regression or complete N7 full stop.

## Checklist

- [x] Exercise real record publication, stale-write refusal, locks, and unsafe files.
- [x] Prove a hot worker stays on the retained directory after root substitution.
- [x] Complete final local verification.
- [ ] Complete the current-head PR review cycle.
