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

- Recompute the remaining request budget after each attempt and retry once
  per second until a fetch succeeds or the budget expires.
- Validate the successful response against the same seeded order.
- Update the fixture's deterministic tree hash and commit SHA.

## Testing Plan

- Reproduce a transient failure and a permanently unavailable Service with a
  deterministic shell test.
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
