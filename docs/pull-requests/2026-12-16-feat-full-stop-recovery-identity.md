<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow-identity): verify fresh-run checkpoint lineage

## Overview

Verify two signed v1 identities and the exact recovery relationship required by N2 §11. Stacked on #3077.

## Motivation

Individually valid signatures cannot show that an operator authorized this checkpoint for this pair of runs, or
that the new run preserves the old constraints. A signed local-mode destination is not a fresh governed capsule.

## Changes in detail

Accept trusted verifier contexts, pinned subjects and the approved checkpoint and authorization IDs separately
from the envelopes. Require the immediate source UUID and identity digest, a new UUID, the same resolved baseline
and a subset of the original runtime classes. Reject changed opaque digests: they cannot prove tighter constraints.

The caller must obtain the authorization from protected records. This check does not issue authority, reconcile
effects, prove containment, validate checkpoint bytes or authorize restoration by itself.

## Testing plan

Check valid narrowed recovery and independent verification of both signatures and pinned subjects. Re-sign
alternative identities to rule out wrong lineage, changed inputs or principals, local mode and widened runtimes.
