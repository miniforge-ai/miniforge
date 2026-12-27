<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Send a signed request to the private local socket

## Overview

Deliver one bounded HTTP/1.1 request to the installed local Sandbox service over a Unix domain socket.

## Motivation

The CLI needs a transport that keeps signed material on the machine, enforces a deadline and never
follows a redirect or automatically repeats a mutation.

## Changes in Detail

API surface class 2 accepts only the local client request shape and a trusted socket path. Require
a protected directory owned by the process user with mode 0700 and a single-link socket owned by
that user. Send origin-form requests with a fixed Host, length and connection policy. Accept one
bounded response in the local service format through EOF. The application still validates the JSON.

## Testing Plan

Exercise real sockets with synthetic requests. Check exact reads and writes, invalid headers, file
aliases, timeout, malformed replies and refusal of redirects. Run the CLI and service against a
private test listener. Check Polylith, default project isolation, lint and the stable test plan.

Run the real deadline checks under the Sandbox project with `bb test:integration`.
Discovery tracks every project test on disk. The integration alias keeps them off the build classpath.

## Deployment Plan

Use only a trusted local installation under protected ancestors and ACLs with a short canonical path.
Supply trusted byte and time limits. Never derive the path from a command or reply. The endpoint
still authenticates each caller. Treat a missing reply as uncertain delivery and recover by operation
status or explicit retry with the original intent and key. Roll back by disabling the socket client.
No listener is installed.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Request builder](https://github.com/miniforge-ai/miniforge/pull/3508)
- [HTTP framing](https://github.com/miniforge-ai/miniforge/pull/3551)

## Checklist

- [x] Keep the default products independent.
- [x] Keep access credentials and signed headers out of diagnostics.
