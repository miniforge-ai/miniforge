<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Stage provider configuration privately

## Overview

Add an internal POSIX file helper for guarded Kubernetes requests.
This is an API surface class 1 change. The caller integration follows
in the Orders acquisition PR.

## Motivation

A worker can exit between writing a temporary configuration and
removing it. A restart must distinguish its abandoned file from a
concurrent worker's live configuration.

## Changes in Detail

Require a dedicated mode 0700 runtime directory with trusted ownership
and protected ancestry. Use the process owner from the trusted OS
probe with a protected temporary root. Require every ancestor to be
owned by this principal or UID zero. Reject links and check macOS
ACLs before staging. Create a fresh mode 0600 file per invocation.
Only consider regular files whose exact reserved name includes the
owning worker PID and a UUID. Reap them when the PID is absent.
PID reuse defers removal until the next sweep after that worker exits.

A refusal before launch carries the provider's unavailable result.
Once the runner starts, its exceptions remain uncertain. Preserve the
primary failure if deleting the temporary file also fails.

## Testing Plan

Use fixture bytes. Check missing and unsafe directories, an abandoned
file beside an unrelated one and a sweep during a live invocation.
Exercise a lost reply and a simultaneous cleanup failure. Run the
Kubernetes provider tests alongside these cases.

## Deployment Plan

Use an empty private directory on local ephemeral storage dedicated
to a single host, account and PID namespace. Never share it across
containers with separate process views. Prepare it on worker startup
and before use. Keep permanent credentials elsewhere. To roll back,
stop dispatch, wait for active workers and reconcile abandoned files
before retiring the directory.

## Related Issues/PRs

- [Standalone lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Orders acquisition](https://github.com/miniforge-ai/miniforge/pull/3803)

## Checklist

- [x] Check the directory before each use.
- [x] Preserve live worker files.
- [x] Keep unknown outcomes distinct from a refusal before startup.
