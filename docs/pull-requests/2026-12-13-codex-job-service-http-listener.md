<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service-http): add the opt-in HTTP listener

## Overview

Part of #2508. Builds on #2871, which supplies the Ring handler. This slice starts and stops a listener with
a validated EDN configuration.

## Motivation

The service composition needs a transport with a bounded request body, explicit bind address, and graceful stop.

## Changes in Detail

- Bind to loopback by default using the same pinned HTTP Kit version as the existing webhook listener.
- Limit request bodies and header lines at the transport. Keep the handler's own body limit.
- Return the bound port and an idempotent stop function. Bind failures return an anomaly.
- Keep TLS and request timeouts at the deployment ingress; the service composition owns runner shutdown.

## Testing Plan

Run the HTTP-base suite, including transport option wiring, pre-bind validation, and repeated graceful shutdown.

## Deployment Plan

The listener accepts an already-configured job service and stays opt-in. Packaging and ownership recovery
remain separate changes.
