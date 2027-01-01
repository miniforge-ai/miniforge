<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Scope Sandbox tool calls to an agent session

## Overview

Add an embedded MCP handler for definition discovery, inspection,
operation status and dry-run plans. API surface class 2. Only the
opt-in Sandbox project includes this base.

## Motivation

The operator client uses human credentials. An agent needs a separate
session and a service decision on each request. A tool call cannot
select the acting identity or provide its own approval.

## Changes in Detail

Use the repository context server's JSON-RPC dispatch pattern with a
separate [MCP initialization](https://modelcontextprotocol.io/specification/2025-06-18/basic/lifecycle)
and [tool profile](https://modelcontextprotocol.io/specification/2025-06-18/server/tools).
Translate closed arguments into typed Sandbox client commands. The
local profile accepts ASCII definition names and versions. Recheck
the returned projection against the original command and limit its
JSON representation to 64 KiB. Return structured output with equivalent
text. Omit internal errors, private fields and unrecognized results.

## Testing Plan

Exercise ordering, notifications, malformed requests, agent identity,
reconnect, revocation between calls and exception handling. Check
plan and environment binding, pending versus verified status, oversized
output and the default project dependency boundary. The supplied test
client simulates service decisions. It cannot qualify agent access.

## Deployment Plan

No process starts on install. A trusted host may call
`ai.miniforge.sandbox-mcp.session/open` after authenticating a holder
with distinct principal and session UUIDs. Feed bounded, duplicate-free
JSON objects serially. The host must keep authorization current through
delivery and supply a client that checks the actual agent delegation,
resource and service policy on every command. Never supply operator
credentials or an operator client. Discard the handler on disconnect.

Keep external serving off until transport, delegated service binding
and parity tests pass. This change supplies no host shell, mutation
tools, Jobs endpoint or automatic installation. Roll back by removing
the optional handler. Preserve service operations and receipts.

## Related Issues/PRs

- [Sandbox and Jobs tools](https://github.com/miniforge-ai/miniforge/issues/3169)
- [Sandbox service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Keep agent and operator sessions separate.
- [x] Require an explicit host client.
- [x] Exercise refusal and reconnect before claiming parity.
