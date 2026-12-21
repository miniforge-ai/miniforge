<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# spec(sandbox) — Propose an independent environment service

## Overview

This proposal on `main` has no PR prerequisites. It defines the local Sandbox milestone and the additional evidence
needed to claim server support. It seeks review of the product boundary and the three scoped amendments.

## Motivation

A standalone operator needs an admission path without a fabricated workflow. A delegated agent needs current authority
on the actual environment, even after a retry or reconnect.

## Changes in Detail

- Index N16 and its N3 observations, N5 controls and N6 qualification matrix for opt-in consumers.
- Separate standalone operations from attested workflow attempts. Preserve Jobs actions and resource schemas.
- Require independent observations of seeded data, revoked access, clone isolation and resource removal.
- Define closed network and preview settings, typed resource events and replay before environment allocation.
- Specify nested data shapes, immutable fixture checks, stream version negotiation and resource bindings.
- Refuse incomplete replay pages and define the evidence format and verification rules.
- Assign audit retention to every resource observation and require failure on lost recording.
- Keep preauthorized standalone withdrawal effective during recording outages without authorizing deletion.
- Specify initial mutation bodies and the next position to request after a replay snapshot.

## Testing Plan

Check the index and relative links, parse the orders example, trace the lifecycle against the existing contracts and
run Markdown lint, Polylith checks and repository tests. Runtime qualification remains open.

## Deployment Plan

Documentation only. No schema registration, provider activation or migration ships here.

## Related Issues/PRs

[Sandbox proposal and implementation sequence](https://github.com/miniforge-ai/miniforge/issues/3162)

## Checklist

- [x] Scope the amendments to Sandbox.
- [x] Separate local acceptance from hosted qualification.
