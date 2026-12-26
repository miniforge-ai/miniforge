<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-client): add a contract-only example

## Overview

Part of #2508. The fictional client submits and inspects one workflow run over the v1 HTTP API.
Base branch is `main`.

## Motivation

Consumers need a reference for request signing, retrying with a stable key, and using the returned run ID.

## Changes in Detail

- Use Python standard-library HTTP only. Sign the exact request bytes and path.
- Provide a fictional workflow request and an invocation with file-based signing keys.
- Require HTTPS for remote origins. Allow a local fixture service to use loopback HTTP.
- Keep the submit idempotency key caller-supplied so a failed connection can be retried with the original bytes.

## Testing Plan

Test against a stub HTTP connection and a known signature. The deployed-service qualification remains
separate and must use the real listener.

## Deployment Plan

No installation or publication. Run the example directly with Python 3.10 or later.
