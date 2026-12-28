<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Handle one accepted private connection

## Overview

Serve one local Sandbox HTTP request over a blocking Unix domain socket accepted by the trusted listener.

## Motivation

A client can stall before authentication or lose the connection after submitting work.
The service needs to close stalled sockets and keep authority stable until it writes the reply.

## Changes in Detail

API surface class 2 checks the accepted endpoint and limits, arms a close timer and reads one
bounded request. The worker acquires the authority lock before loading current settings.
It keeps the lock through authentication, the authorized handler call and delivery.
A deadline closes the socket. It never retries or cancels an accepted operation.

## Testing Plan

Use disposable sockets and synthetic credentials. Exercise duplicate headers, an incorrect endpoint,
bad framing, blocked input and a deadline while waiting for authority. Disconnect during settings
lookup and after dispatch. Check the CLI and handler together, lint, Polylith and the stable suite.

Run the real deadline checks under the Sandbox project with `bb test:integration`.
Discovery tracks every project test on disk. The integration alias keeps them off the build classpath.

## Deployment Plan

The trusted host binds a protected socket, limits workers and supplies a private timer that removes
cancelled tasks. Keep the timer running until all connections close. Serialize authority changes
on the supplied lock. Check session and object access on each request and before effects.
Bound handler execution separately. A missing reply can follow delivery. Reconcile uncertain work
before any retry. On rollback stop accepting requests, drain the workers and preserve the journal.
This change does not start a listener.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [HTTP framing](https://github.com/miniforge-ai/miniforge/pull/3551)
- [Authenticated handler](https://github.com/miniforge-ai/miniforge/pull/3527)

## Checklist

- [x] Keep the service local and opt-in.
- [x] Close each connection without automatic resubmission.
