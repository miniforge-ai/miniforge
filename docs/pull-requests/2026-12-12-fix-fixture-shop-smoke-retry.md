<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Fix fixture-shop smoke startup retry

## Overview

The synthetic fixture-shop smoke hook retries failed frontend HTTP requests
within its ten-second budget. The base is `main` and the change is scoped
to the agent-environment integration fixture.

## Motivation

A frontend Deployment can become available before its Service route works
from the smoke caller. On Docker-backed Kind with Kubernetes v1.34.3 on arm64,
the original hook got a connection refusal immediately after each of five
frontend restarts. The same request succeeded one second later in every trial.

## Changes in Detail

- Give curl the remaining budget and wrap the wget fallback in an overall
  timeout. Retry once per second while time remains and discard late replies.
- Validate the successful response against the same seeded order.
- Update the fixture's deterministic tree hash and commit SHA.

## Testing Plan

- Cover startup retries, an unavailable Service, a curl request that consumes
  the budget, and a wget response that arrives at the deadline.
- Run the fixture guard and repository integration tests.
- Verify five live frontend restarts with the patched hook. The BusyBox wget
  path also passed with a reachable frontend and returned a nonzero exit when
  the frontend pods were absent.

## Deployment Plan

The updated hook ships with the integration test fixture.

## Related Issues/PRs

- #2511 tracks multi-service stack acceptance.
- #2742 introduced fixture-shop.

## Checklist

- [x] Confirm the original startup failure on the synthetic fixture.
- [x] Verify the bounded retry on the disposable Kind cluster.
