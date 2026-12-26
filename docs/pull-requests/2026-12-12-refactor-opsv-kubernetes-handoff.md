<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(phase-opsv): separate Kubernetes effect launch from response

## Overview

Retain one request, one deadline, and one owned response. Expose separate
transport steps so an N8 full-stop gate can order the handoff without
waiting for the provider's response.

## Changes in detail

Prepare the exact request and its deadline without starting any I/O.
The start step enforces interruption and remaining time and either
returns a pending response or refuses before submission. The separate
observation step always disposes of the owned transport and uses the
original deadline. The existing provider wrapper still does all three
steps in order and does not retry.

## Testing plan

Use a fake transport to prove preparation is inert, start does not
observe, expiry refuses before submission, and expiry after submission
still disposes of the pending request. Exercise the existing replica
and load provider integrations with their mocked transport.

## Deployment plan

This refactor does not add dispatch authority or claim to implement the
N8 durable ordering gate. No live Kubernetes, Prometheus, or GitHub
effects are needed to test it.
