<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): bound Kubernetes admission by the remaining grant lifetime

## Overview

Keep a delayed storage read from admitting a request after grant expiry.
Base: main. This is the authorization prerequisite for #3065.

## Motivation

The host clock callback can overlap revocation. Reading the stored grant
again catches that change, but an unchanged grant can expire during I/O.

## Changes in detail

Pin the context and exact effect, sample elapsed time independently of
the host clock, and require unchanged stored authority inside the remaining
grant lifetime. No transport or observation deadline changes.

## Testing plan

Simulate elapsed time during the last durable read without sleeping.
Check refusal and retained transaction state with a mocked Kubernetes
transport. Verify unchanged grants still permit one request.

## Deployment plan

No rollout, new permissions or live traffic. Refused admission does not
prove that an earlier request has settled.

## Related issues and PRs

[#3065](https://github.com/miniforge-ai/miniforge/pull/3065) uses this
check again after preparing the HTTP request.

## Checklist

- [x] Java 21 and Babashka each passed 27 tests and 930 assertions.
- [ ] Pass CI, automatic and full review on the signed head.
