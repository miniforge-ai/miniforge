<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(stratum): support an isolated linter at the existing task boundary

## Overview

Let the lint gate and commit hook use a dedicated Unix socket in workers.
Keep the pinned local dependency for workstations and CI without a socket setting.

## Motivation

The catalog needs the same lint checks as a developer without granting generated
code access to the private repository. Intercepting every Babashka command makes
unrelated tasks depend on a generated launcher.

## Changes in detail

Use one versioned lint policy. Send only the operation and file contents.
Call the pinned parser interface in the offline service and return coordinates and optional fixes.
Treat incomplete responses and unavailable sockets as tool errors.

## Boundaries

`stratum` selects the command from `stratum.policy`. The explicit client and
the server both use `stratum.wire` for framing and `stratum.lifecycle` for
deadlines. The service drives the server. No dependency points from policy,
framing or cleanup back to a caller.

The path setting is optional. Setting it commits the invocation to the
socket even when the connection fails. The listener loads the public parser
functions before binding. Each request runs on a daemon thread with a deadline.
A stuck parser terminates the listener after the configured shutdown grace.
There are no tool subprocesses. The client checks sources before each rewrite
and verifies every expected file after the last batch. Each batch must fit
the file count and the encoded UTF-8 JSON limit. A single oversized file
fails before sending any requests. When fixes or diagnostics grow beyond one
reply, the service requests a split. The client retries the two halves with
the same snapshots and fails closed if even one result cannot fit.
On shutdown the listener removes only
its own socket, checking its filesystem identity without following links.

## Testing plan

Run the normal task suite with and without the isolated transport. Exercise
oversized and malformed frames, failed connections, shutdown and batch boundaries.

## Deployment plan

No socket is selected by default. The Actions integration follows in
[#3215](https://github.com/miniforge-ai/miniforge/pull/3215).

## Related work

Based on `main`. No prerequisite PR. This supplies the transport for #3215.

## Checklist

- [x] Exercise the real tool via the socket with the repository's lint fixtures
- [x] Verify failure handling and cleanup
- [x] Check the default dependency resolver in the normal commit hook
