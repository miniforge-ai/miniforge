<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Serve repeated requests on the private local socket

## Overview

The opt-in Sandbox host accepts successive connections from an enrolled
operator. It keeps one connection active at a time and uses the existing
local HTTP framing, authentication and response limits.

## Motivation

A service needs to survive a disconnected client, recognize withdrawn
access on the next request and release its endpoint on shutdown.

## Changes in Detail

Check the installation and current owner under the service lock before
signaling readiness. Pin the owner, credential path and target for the
listener lifetime. Rebuild the capability routes on every request under
the same lock. The connection deadline covers a silent peer and a blocked
reply. A disconnected client can still have an admitted operation.

Poll for drain while idle. Stop taking requests, finish the current
connection and close the selector and timer before releasing the socket.
Report successful shutdown only after the listener confirms path removal.

## Testing Plan

Exercise startup refusal, a failed readiness callback, a silent client,
invalid proof, revoked access, a replaced target and a successful fresh
connection. Check the service lock and socket after shutdown.

## Deployment Plan

Use only on a private Unix socket with protected ancestors. Preflight
the enrollment, credential file and provider in the trusted installation
callback. Keep callbacks bounded. Supply a dedicated service thread.
Supply the listener backlog, idle poll interval, shutdown timeout,
connection deadline and byte limits in trusted installation settings.
The host rejects a backlog over 1024, idle intervals over one second and
shutdown or connection timeouts over 30 seconds. Both byte limits must stay at or below
8 MiB.
Use the authority lock to move from `:serve` to `:drain`. Wait for
the host to return before replacing an installation. On rollback drain
separately scheduled work and retain the ledger and outstanding leases.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Independent distribution](https://github.com/miniforge-ai/miniforge/issues/3170)

## Checklist

- [x] Check the local owner and pin the target before serving.
- [x] Keep connection handling bounded and serialize authority changes.
- [x] Preserve operations and leases across listener shutdown.
