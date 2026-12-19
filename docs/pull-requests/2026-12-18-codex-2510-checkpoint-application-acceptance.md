<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Independently evaluate checkpoint application material

## Overview

Provide a trusted application acceptance adapter for a native worker checkpoint. The adapter retrieves immutable,
currently authorized candidate records for internal validation, evaluates an independent assertion, and retains its
outcome in the existing pinned authority ledger.

## Motivation

The checkpoint continuation and acceptance store need a concrete application proof reader. Native worker status and
agent-authored success cannot establish that proof.

## Changes in detail

- Verify the committed workflow reference and exact source provenance before retrieving each immutable artifact through
  `artifact.interface/inspect-candidate` under current tenant, run, reader, label and policy authority.
  The full record digest must equal the checkpoint's expected artifact digest.
- Give the trusted application assertion the verified material. Recheck material and application acceptance authority
  before retaining either approval or rejection with its evidence digest and policy revision.
- Use the pinned authority ledger's create-only publication, including exact pending-write recovery.
  Resolve the checkpoint proof for #3115 and the scoped per-artifact proof for #3116 from the same durable decision.

## Testing plan

Synthetic tests read actual immutable labeled candidate records retained outside the fake worker environment. They
exercise approved and rejected assertions, scope and provenance denial, digest substitution, authority changes during
verification, immutable decision reopening, and interrupted durable publication. The earlier acceptance and continuation
suites run with the new application proof reader.

From `projects/agent-environments`, run:

```bash
clojure -M:integration -e "(require 'clojure.test 'ai.miniforge.worker-model.checkpoint-application-integration-test 'ai.miniforge.worker-model.checkpoint-acceptance-test 'ai.miniforge.worker-model.checkpoint-continuation-test) (let [r (clojure.test/run-tests 'ai.miniforge.worker-model.checkpoint-application-integration-test 'ai.miniforge.worker-model.checkpoint-acceptance-test 'ai.miniforge.worker-model.checkpoint-continuation-test)] (System/exit (if (zero? (+ (:fail r) (:error r))) 0 1)))"
```

## Deployment plan

The trusted host opens the application adapter on the pinned worker environment and supplies workflow checkpoint
inspection, exact source artifact provenance, current authorization and the read-only independent business assertion.
Checkpoint acceptance uses `:read-checkpoint-proof!`; accepted artifact reads use the separate #2512 accepted
artifact read boundary with `:read-artifact-acceptance!` for the exact approved checkpoint candidate. The actual read
boundary is in #3116. Internal candidate inspection is only for application validation.

The supervisor must still provide trusted restore destinations and coordinate successor placement and launch. Live
Nitro qualification and the final job-service acceptance path remain separate.

## Related issues and PRs

- Ref #2510. Base branch `main`.
- Depends on merged #3108, #3109 and #3115.
- Related #3116 covers accepted artifact release.

## Checklist

- [x] Local conformance.
- [ ] Exact-head review and CI.
