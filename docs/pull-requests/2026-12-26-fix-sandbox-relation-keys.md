<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(sandbox) — Use exact keys in relationship decisions

## Overview

Use value equality for the identifiers and permissions in a Sandbox
relationship decision. Preserve the existing checker interface.

## Motivation

A sorted collection can consider two distinct UUIDs equal. A principal
absent from a snapshot could then receive another person's permissions.
The same risk applies to group bindings, role pins and action membership.

## Changes in Detail

- Check snapshot limits before indexing stored identities and assignments.
- Reject ambiguous indexes if rebuilding them would lose an entry.
- Resolve role references by exact pin. Normalize permission membership
  before inheritance. Preserve the submitted order of binding diagnostics
  and charge the original include edges to the work limit.

## Testing Plan

Exercise exact and absent identities, object visibility, unknown groups,
missing role versions, read versus execution and inherited denial. Include
ordinary sorted controllers and conflicting duplicate bindings. Rerun
activation, admission, policy, opt-in and full tests.

## Deployment Plan

Reactivate the trusted policy on upgrade. Publishers must retain all
entries before constructing any collection. The checker cannot reconstruct
records that a producer already dropped. If rolling back, stop serving
decisions until the publisher supplies ordinary maps and sets and the
denial controls pass again. No ledger change is needed.

## Related Issues/PRs

- [Sandbox authorization](https://github.com/miniforge-ai/miniforge/issues/3163)
- [Approval review](https://github.com/miniforge-ai/miniforge/pull/3493)
- [N16](../../specs/normative/N16-sandbox.md)

## Checklist

- [x] Keep the Jobs interface and action vocabulary unchanged.
- [x] Deny access on ambiguous input.
- [x] Test allowed and refused outcomes.
