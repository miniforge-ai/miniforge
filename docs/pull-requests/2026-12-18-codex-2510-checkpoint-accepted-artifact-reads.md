<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Read the accepted immutable artifacts of a checkpoint

## Overview

Compose the independently retained checkpoint approval and application artifact proof with the accepted artifact read
boundary. Provide the checkpoint continuation gate with a source-bound digest reader derived from the same operation.

## Changes in detail

- Require the exact retained checkpoint, artifact identity and digest, tenant/run scope and authenticated reader.
- Call the accepted artifact boundary with trusted current authorization and the independent application proof reader.
  Require the artifact proof to belong to the retained checkpoint receipt and recheck the retained approval.
- Return the accepted immutable record and digest to the trusted restoration caller. The digest reader refuses a
  different source worker binding.

## Testing plan

A synthetic completed worker creates retained immutable labeled artifacts outside its environment. The independent
application accepts the verified result and the acceptance store retains the exact checkpoint. The tests deny release
before retention, denial of authority, foreign scope, unrelated receipts and other candidates. They then retrieve the
accepted record and restore its synthetic payload to a trusted path in a fresh fake worker environment.

From `projects/agent-environments`, run:

```bash
clojure -M:integration -e "(require 'clojure.test 'ai.miniforge.worker-model.checkpoint-artifact-integration-test) (let [r (clojure.test/run-tests 'ai.miniforge.worker-model.checkpoint-artifact-integration-test)] (System/exit (if (zero? (+ (:fail r) (:error r))) 0 1)))"
```

## Deployment plan

The trusted supervisor provides the actual checkpoint acceptance and application proof readers and current artifact
authorization. It uses the digest reader to prepare continuation, then reads each accepted record before restoring
material to host-approved destinations. The restoration caller owns the destination format and path mapping.

## Related issues and PRs

- Ref #2510.
- Depends on #3116 for the accepted artifact read interface and #3120 for independent application verification.
