<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service-http): dispatch v1 requests to the service

## Overview

Part of #2508. The opt-in HTTP base now exposes a Ring handler for the v1 route table. Base branch is `main`.

## Motivation

A server can dispatch to the existing authenticated service operations without reimplementing identity or policy.

## Changes in Detail

- Map route methods, path parameters and query parameters to public service operations.
- Read at most one byte beyond the configured request limit. Give the authenticator the observed path, query,
  signed headers and body digest, and decode submit bodies as strict UTF-8.
- Encode service records and contract errors without exposing internal anomaly details.
- Return liveness independently of write readiness.

## Testing Plan

Run the HTTP base tests. Handler coverage exercises signed request material, dispatch, overflow, cursor query
handling and refusal redaction.

## Deployment Plan

This slice supplies the handler. Listener configuration, timeouts and server lifecycle belong to deployment.
