<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Bind a private local service socket

## Overview

Let the trusted local host run a listener inside a protected directory.

## Motivation

A startup attempt must leave existing endpoints alone.
Shutdown must preserve any replacement and report an interrupted drain.

## Changes in Detail

The API surface class 2 boundary checks the canonical path, process owner,
directory permissions and ancestors before binding a Unix domain socket.
It closes the channel after the host returns. It checks the socket identity,
link count, type and protected parent again before removing the entry.

## Testing Plan

Open a client, drain, reopen, inject failures and replace the entry.
Check aliases, permissions and interruption. Run focused tests, Polylith and the stable suite.

## Deployment Plan

Supply a trusted short pathname and secure all ancestors, ACLs and temporary storage.
Reserve the name for the entire call. The host owns authentication and must drain workers
before returning. Investigate stale entries before restart. Never unlink them automatically.
On rollback stop accepting connections and preserve the service stores.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Connection worker](https://github.com/miniforge-ai/miniforge/pull/3557)

## Checklist

- [x] Keep the listener opt-in.
- [x] Preserve existing paths.
