<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service-http): route and encode the v1 job API

## Overview

Add the HTTP route table, contract response formatting, and signed-header parsing for #2508.
The opt-in job-service project composes the base with the job contract. The request handler uses
these operations in the next PR.

## Layer

HTTP base. The project declares the internal Polylith dependencies.

## Changes

- Match the method, route parameters, and allowed query parameters.
- Encode contract results and errors with cache and retry headers.
- Read signed request metadata from the received method, target, headers and body bytes. Only the
  canonical lowercase UUID form is accepted for the principal.

## Known Limits

This slice exposes no network listener. Routing to the job-service operations, HTTP body limits,
and server timeouts are follow-up work.

## Testing

The base passed four tests and 18 assertions. Coverage includes path and query parameters, method mismatch,
response headers, canonical principal IDs and the body hash.
