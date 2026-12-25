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
Run the tool in fresh scratch space and return coordinates and optional fixes.
Treat incomplete responses and unavailable sockets as tool errors.

## Boundaries

`stratum` selects the command from `stratum.policy`. The explicit client and
the server both use `stratum.wire` for framing and `stratum.lifecycle` for
deadlines. The service drives the server. No dependency points from policy,
framing or cleanup back to a caller.

The path setting is optional. Setting it commits the invocation to the
socket even when the connection fails. A single request owns the parser
until its process tree has finished. The sender checks the status and all
coordinates before applying edits. A changed input blocks its replacement.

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
