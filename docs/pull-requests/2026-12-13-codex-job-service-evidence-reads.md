<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): read authorized artifact and receipt references

## Overview

Part of #2508. Wire the artifact and receipt metadata contract to a trusted
evidence reader.

## Motivation

The service has the authoritative run scope and read decision. It must
resolve both before asking any provider for private evidence.

## Changes in Detail

- Bind evidence queries to the stored run and scope after read authorization.
- Check the reader's reply against the run identity, scope, operation and
  requested artifact ID. Validate the closed evidence record before returning it.

## Testing Plan

Run the job-service tests. The evidence test covers authorized reads, another
principal and tenant, malformed provider records and forged acceptance fields.

## Deployment Plan

Supply a trusted provider backed by the application's evidence store. This slice
prepares metadata reads. HTTP routes and artifact content delivery follow separately.
