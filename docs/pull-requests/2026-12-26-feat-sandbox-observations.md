<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Check standalone observations

## Overview

Start the opt-in Sandbox project with the version 1.0 event reader. It has
no executable entry point. The workflow registry and Jobs contract stay unchanged.

## Motivation

A create can fail before an environment exists. A clone can refer to two
environments. A reader needs to distinguish a valid observation from a
well-formed event belonging to a different operation or lease.

## Changes in Detail

- Check the negotiated Sandbox event version before decoding a bounded
  UTF-8 document. Reject duplicate keys, unsupported types and extra fields.
- Validate all seven payloads. Keep the decimal precision of usage times.
  Accept both RFC 3339 separator cases and require the uppercase Z suffix.
  Order inserted seconds between 23:59:59 and midnight.
  Enforce safe integer positions, revisions and lease generations.
- Compare each event with trusted tenant, operation, producer, source, target
  and generation values. The caller explicitly marks absent bindings with nil.
- Register the component in development and the new opt-in project.
  Traverse the dependencies of every default product in the isolation tests.

## Testing Plan

Exercise denial before accepting an observation. Cover unsupported negotiation,
malformed JSON, incompatible versions, substitutions, failed creates before
allocation, clone source and destination, cleanup and stale lease generations.
Run the component tests, opt-in traversal, Polylith and the complete test task.

## Deployment Plan

This class 1 reader consumes the existing N3 Sandbox JSON profile.
Review the [IERS leap-second table](https://hpiers.obspm.fr/iers/bul/bulc/Leap_Second.dat)
with each Bulletin C. The reader recognizes insertions through Bulletin C 72.
Set an input byte limit and authorize the operation before reading.
Derive expected bindings independently of the event. Stop before advancing
the cursor on failure. Never authorize work from a decoded event.
Rollback removes the reader. No stored format or configuration changes.

## Related Issues/PRs

- [Lifecycle service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Independent Sandbox](https://github.com/miniforge-ai/miniforge/issues/3162)
- [Observation contract](../../specs/normative/N3-delta-sandbox.md)

## Checklist

- [x] Reject unknown fields, version mismatches and substitutions.
- [x] Keep default products independent of Sandbox.
- [x] Leave persistence, replay, HTTP and provider activation to subsequent work.
