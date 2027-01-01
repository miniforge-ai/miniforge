<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Serve a bounded Sandbox agent stream

## Overview

Provide a standard input and output adapter for one authenticated
Sandbox agent. API surface class 2. The embedded entry point serves
the existing read and plan tools.

## Motivation

A caller that disconnects must negotiate a fresh session. A revoked
delegation must stop a pending reply even when the service returned
data before revocation.

## Changes in Detail

Use newline-delimited UTF-8 JSON-RPC as specified by the
[MCP transport](https://modelcontextprotocol.io/specification/2025-06-18/basic/transports).
Read one message at a time. Accept CRLF, reject duplicate keys and
require exactly one value per line. Return a generic parse error for
malformed JSON. Stop on incomplete input or a frame above 65,536
bytes before LF. Limit the total number of containers per input to
64 and each encoded reply including LF to 262,144 bytes.

Before dispatch, require an active holder under the host's authority
lock. Check again after encoding, immediately before writing. Stop on
withdrawal, interrupted work or failed output. Keep the streams under
host ownership. No request, credential or exception details are logged.

## Testing Plan

Use byte streams and a simulated service decision. Initialize, read the
catalog, reconnect without initialization and reject an operator holder.
Test malformed UTF-8, multiple JSON values, duplicate keys, excessive
nesting, disconnected output and interrupted work. Withdraw authority
during a request and while encoding a response. Verify that no further
call reaches the client.

## Deployment Plan

Use `ai.miniforge.sandbox-mcp.stdio/serve!` in a trusted host after
authenticating the agent and its unique session. Provide the service
client required by `session/open`. Provide a synchronous guard that
verifies the holder and calls its body once under the authority lock.
Pass the body a live permission predicate. Return the body's boolean
result. Bind the client to the agent and authorize each request on the
actual object. Never supply operator credentials.

The host must enforce independent deadlines for reads, service calls
and output, interrupt stalled workers and close the streams on return.
Keep diagnostics off standard output. Start a fresh handler after a
disconnect and reconcile pending work before retry. For rollback,
stop accepting streams, close existing sessions and retain service
records. No default startup, provisioning, Jobs transport or production
delegation is enabled here.

## Related Issues/PRs

- [Agent tools](https://github.com/miniforge-ai/miniforge/issues/3169)
- [Session handler](https://github.com/miniforge-ai/miniforge/pull/3818)

## Checklist

- [x] Bound messages before parsing.
- [x] Refuse stale authority before delivery.
- [x] Preserve the opt-in project boundary.
