<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(execution-grant): bind the durable full-stop record to workflow identity

## Overview

The protected run-authority store now supports registration, lookup, and full stop for an exact controller-verified
workflow identity digest.

## Motivation

N8 requires the durable stop to name the Workflow UUID and attested identity digest. A UUID-only call must not alter or
reopen an identity-bound run.

## Changes in detail

Use the existing create-only reservation and compare-and-write transition. Refuse mismatched digests, and keep legacy
records separate without inferring an identity. The new entry points do not verify signatures, issue attempts, or
serialize launch.

## Testing plan

Reject malformed digests before storage. Use a qualified temporary root to verify legacy and foreign callers fail
closed. Requalify the root after persisting stop and confirm registration remains forbidden.
