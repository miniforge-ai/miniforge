<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-contract): describe artifact and receipt references

## Overview

Part of #2508. Define the v1 metadata for a run's artifact listing and
details and its receipt listing.

## Motivation

The client needs immutable references to evidence without receiving provider
credentials, storage paths or internal receipt payloads.

## Changes in Detail

- Describe an artifact using its ID, content digest, byte count and lowercase
  MIME essence. The contract provides a helper to normalize provider metadata.
- Describe a receipt using its ID, kind, time and immutable record digest.
- Publish the closed JSON Schemas and their service descriptor digests.

## Testing Plan

Run the job-contract tests. Cover wire round trips and refusal of invalid
metadata and acceptance claims in a receipt reference.

## Deployment Plan

The service will project these records from a trusted, run-scoped source and
authorize the read before consulting that source. This change defines the wire
records and adds no routes.
