<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Read one local mfs command

## Overview

Add an opt-in Sandbox CLI base for one command per invocation.

## Motivation

The local client needs the same operation across transports, including the original request bytes and key
when a caller retries after a disconnect. Credentials and service addresses belong to trusted configuration.

## Changes in Detail

API surface class 2 accepts explicit argument vectors and bounded standard input. Construct the first-party
client command, including the original key and bytes for mutations. Read commands leave standard input alone.
Return one JSON document. Use catalog messages and stable exit codes. No implicit retries.

## Testing Plan

Check every command, ambiguous arguments and over-limit bodies. Exercise locale fallback, offline help,
version, interruption, private diagnostics and unknown outcomes. Check opt-in boundaries, Polylith and tests.

## Deployment Plan

No executable is installed. The launch adapter must supply a trusted version, deployed limit and client. The client
checks service identity and capabilities, validates and signs requests, and returns authorized, bounded
projections. Write stdout once and return the supplied status. Keep logs on stderr. A lost acknowledgement
requires status recovery or retry with the same key and intent. Roll back with the opt-in product.

## Related Issues/PRs

- [Local service and CLI](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Operations](../../specs/normative/N5-delta-sandbox.md)

## Checklist

- [x] Keep the default dependency graphs separate.
- [x] Leave authorization and the operation ledger with the service.
