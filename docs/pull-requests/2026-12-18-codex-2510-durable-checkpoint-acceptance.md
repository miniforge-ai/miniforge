<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Durable accepted worker checkpoint evidence

## Overview

Retain the independently verified checkpoint and acceptance receipt in the native worker controller's pinned authority
ledger so a recreated supervisor can read the exact accepted source before a fresh attempt.

## Motivation

The checkpoint continuation gate introduced by #3109 requires trusted acceptance evidence from durable history.
The application must retain the accepted candidate and proof independently of native output or session state.

## Changes in detail

- Reuse the receipt proof matching from #3109 for both publication and continuation admission.
- Publish one immutable accepted candidate and its confirmed receipt under the source tenant, run, task and attempt in
  the existing pinned authority ledger. Reads also compare the exact worker binding and validate the retained evidence.
- Reopen accepted evidence without contacting the application verifier again. Resume an unconfirmed create only with the
  independently verified identical candidate and receipt using the existing publication fence.
- Supply the retained proof through the reader consumed by `prepare-continuation!`.

## Testing plan

The agent-environments project tests exercise the actual pinned local ledger, lossless checkpoint timestamps, independent
approval, supervisor reopen, exact-source isolation, interrupted publication before candidate or receipt acknowledgement,
concurrent contenders and the existing continuation gate consuming the reopened proof.

From `projects/agent-environments`, run:

```bash
clojure -M:integration -e "(require 'clojure.test 'ai.miniforge.worker-model.checkpoint-acceptance-test 'ai.miniforge.worker-model.checkpoint-continuation-test) (let [r (clojure.test/run-tests 'ai.miniforge.worker-model.checkpoint-acceptance-test 'ai.miniforge.worker-model.checkpoint-continuation-test)] (System/exit (if (zero? (+ (:fail r) (:error r))) 0 1)))"
```

## Deployment plan

The trusted supervisor opens `worker-model.interface.checkpoint-acceptance/open!` on its pinned environment with an
independent application proof reader. It publishes the verified checkpoint while the workflow owns the source attempt,
then reopens and reads the retained candidate and proof on recovery. The proof reader must consult durable independent
application acceptance and must not infer approval from native completion, worker messages or artifact contents.

The supervisor remains responsible for constructing the committed checkpoint and source-owned artifact references,
fencing and deleting the source, reconciling every governed effect, restoring verified material in a reserved fresh
lease, and starting the admitted submission. The hosted supervisor and placement integration is tracked separately from
this PR. Live Nitro qualification remains open.

## Related issues and PRs

- Ref #2510. Base branch `main`.
- Depends on merged #3109.

## Checklist

- [x] Local durable-store tests.
- [ ] Current-head review and CI.
