<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(effect-transaction): settle provider responses outside admission

## Overview

Let an authorized caller order just one provider launch with an
admission gate, then wait for that launch after releasing the gate.
This is a building block for N8 full stop; the caller still owns
authority, ordering, durability, and containment.

## Changes in detail

Reuse the existing one-shot synchronous callback protection. A caller
cannot fabricate a transport handoff, start twice, or escape a callback
to another thread. Only the captured launch result opens observation.
Refusal before launch differs from loss of confirmation after launch.
The observer disposes of the owned transport even if admission unwound.

## Testing plan

Use in-memory ports to establish ordering, exactly-once observation,
failure classification, cross-thread refusal, and interruption. Rerun
existing synchronous dispatch tests. No live effects are involved.

## Deployment plan

The existing synchronous provider API is unchanged. The new interface
does not admit effects by itself and has no default installation.
