<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(worker-model-http) Serve governed Responses for native Codex

## Overview

Adds one opt-in JVM `POST /v1/responses` route to the agent-environments
profile, and an explicit native Codex worker that uses it. The worker pins
Codex CLI 0.177.3 at preflight and uses its custom Responses provider with
a workload bearer. Provider credentials stay in the trusted service.

## Changes in Detail

- Assemble and bound a text and local-tool request for the pinned model.
  Remove CLI session metadata, local input IDs and cache keys. Keep typed
  assistant output in follow-up requests. Keep provider
  storage disabled and use reasoning effort `none`. Refuse hosted tools,
  remote media, provider-side conversation references and unrecognized wire
  fields.
- Resolve a prepared invocation for the exact normalized bytes and call
  the existing governed spend executor. Authenticate again and recheck
  the live data policy, grant and lease before calling the provider.
- Buffer the typed provider result so settlement precedes any SSE output
  to the worker. A duplicate invocation or one with an unknown outcome
  retains its original effect and cannot trigger another provider call.
  The trusted Responses executor sends the signed request bytes to its
  fixed endpoint and disables redirects.

## Testing Plan

Run `clojure -M:poly test brick:agent-worker:worker-model:worker-model-http`.
The HTTP tests use a signed effect ledger and a synthetic provider. They
exercise a successful dispatch, forbidden request shapes, wrong
credentials, stale lease, denied policy, duplicate delivery and uncertain
provider outcomes. A loopback upstream also verifies provider credential
separation and redirect refusal.

Locally, Codex CLI 0.177.3 ran inside an isolated Linux container with a
synthetic provider. It made two governed requests, ran a workspace-write
tool, and produced the expected fixture file.

## Deployment Plan

Compose the gateway handler with trusted live workload authentication,
a durable resolver for exact signed intents, a context eligibility policy
and the provider port. Set deployment-specific connection and read
timeouts through the provider EDN settings. Terminate TLS in front of the loopback listener.
Select the governed worker explicitly and issue a short-lived workload
bearer in `MINIFORGE_MODEL_TOKEN`. Install the pinned Codex CLI with an
isolated home. Pin the same model in the worker submission and gateway
profile. The fixture uses `gpt-5.4-2026-03-05`, which supports reasoning
effort `none`. The target owns egress enforcement. Encrypted reasoning
and provider-managed conversation state require a separate profile.

## Related Issues and PRs

- Continues #2509 using #2926 and #2456.
- The live workload composition and protected pilot qualification remain under
  #2509, #2505 and #2510.
