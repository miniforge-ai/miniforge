<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Portable accepted worker checkpoint admission

## Overview

Add a trusted checkpoint admission extension to `worker-model` for the native worker pilot (#2510).
A completed worker turn does not establish acceptance, and the accepted state must survive the original worker's deletion.

## Motivation

The supervisor needs one admission boundary to check the independently accepted portable state, its source, and settled
effects before it can restore material into another worker.

## Changes in detail

- The candidate includes the exact source `agent-worker` binding, the committed workflow checkpoint reference, and
  immutable source-owned artifact IDs and digests of their complete records.
  The independent acceptance port resolves the approval proof for the candidate from trusted durable history.
  The gate requires the same receipt and content digest before and after effect reconciliation.
- The gate verifies the source's deletion via the environment ledger, rechecks stored material, and reconciles pending
  governed effects using the existing effect transaction vocabulary and owned reconciliation.
  The receiver confirms durable terminal records even on retry. The gate rereads the complete inventory and requires
  an exact match with the confirmed records.
- The successor retains the tenant, principal, run, task and configuration digest, uses the next attempt and a different
  environment UID with a higher lease generation, and must have a live lease.
- An accepted checkpoint is portable data. The fresh submission contains no resumed native session or process reference.

## Testing plan

The project integration test uses a fake environment and two fake worker controllers, a real local effect transaction
store, and an independent fixture assertion.
It exercises a completed turn with an incorrect result, a corrected artifact, lost effect response, durable
reconciliation, refusal of missing acceptance or substituted material and bindings, and restoration into the fresh
lease.

From `projects/agent-environments`, run:

```bash
clojure -M:integration -e "(require 'clojure.test 'ai.miniforge.worker-model.checkpoint-continuation-test) (let [r (clojure.test/run-tests 'ai.miniforge.worker-model.checkpoint-continuation-test)] (System/exit (if (zero? (+ (:fail r) (:error r))) 0 1)))"
```

## Deployment plan

The opt-in hosted supervisor must wire the trusted ports and reserve the destination attempt under its durable
recovery protocol.
It must fence source admission and revoke credentials before deletion, obtain the exact committed reference through
`workflow.interface.checkpoints/inspect-current-checkpoint-reference!`, resolve verified source-owned immutable
artifact-record digests through the artifact store, and supply the independently recorded acceptance proof for the source.
Its effect inventory must cover every governed receiver and return an anomaly if any pinned store is unavailable.
Reconciliation uses the owning receiver's existing transaction port.

After preparing the continuation, the supervisor must verify and restore the same checkpoint and artifacts into the
reserved lease before calling `agent-worker.interface/start!` on the returned submission.
The supervisor must make restoration and launch retry-safe, and independently record the outcome. This PR exercises the
contract locally with fake ports. Service integration and live native Nitro qualification remain open.

## Related issues and PRs

- Ref #2510. Base branch `main`.
- Related native session recovery: #3098.

## Checklist

- [x] Fake worker and local effect-store integration coverage.
- [ ] Required CI checks and current-head review.
