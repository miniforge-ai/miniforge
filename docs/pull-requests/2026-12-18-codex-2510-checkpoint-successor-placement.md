<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Reserve and restore a checkpoint successor placement

## Overview

Retain one exact successor intent for a failed, settled supervised placement with independent checkpoint approval
and verified provider deletion. Preserve the original job run/attempt index and link subsequent worker attempts
through their predecessor placement. Confirm restoration before admitting a successor launch.

## Changes in detail

- Verify the source placement, pinned lease history and retained checkpoint acceptance before reserving a successor.
- Bind the successor to the tenant, run, logical task, principal, worker configuration, next worker attempt, admitted
  request, provision and spend grants, prompt digest and launch identity. Publish the exact link before its placement
  intent. Exact reentry can resolve either one but cannot substitute a different plan.
- Acquire and attach the fresh lease through the existing environment and worker contracts. Use the existing
  continuation gate for accepted material and complete owner-confirmed effect reconciliation. Acknowledge restoration
  against the exact preparation before reserving a launch. Reconcile an existing launch without rewriting its files.

## Testing plan

The fake provider tests exercise source approval and deletion, conflicting task/attempt/prompt, retained lineage on
reopen, interrupted link and restore publication, effect settlement refusal before restoration, a newer lease and
worker attempt, and resume without rewriting material. The launch boundary is instrumented in the restoration test.

From `projects/agent-environments`, run:

```bash
clojure -Sdeps '{:paths ["../../components/job-runner-environment/test"]}' -M -e "(require 'clojure.test 'ai.miniforge.job-runner-environment.successor-test) (let [r (clojure.test/run-tests 'ai.miniforge.job-runner-environment.successor-test)] (System/exit (if (zero? (+ (:fail r) (:error r))) 0 1)))"
```

## Deployment plan

The hosted runner opts in using `:continuation-plan!` and `:continuation-ports!` with its existing recovery plan port.
The supervisor retains a pending job while it follows the exact successor link under the original run ownership lock.
The plan callback must be able to reopen the exact admitted successor plan and grant identities after uncertain
publication. The supervisor supplies the trusted checkpoint and effect readers, and restores verified accepted
material to approved destinations. It recovers a terminal successor outcome through the original job attempt.
Job-service composition supplies the application-specific workflow checkpoint inspection, accepted artifact reads and
trusted restore destinations. Before enabling hosted continuation through the service, cancellation must resolve the
current successor under the original job run lock and correlate the service control attempt with its root job attempt
and the successor attachment with its current worker attempt. The exact cancellation binding in #3111 currently
requires equal job and worker attempts; the successor-aware control adapter and its fault tests belong to a follow-up.
Live target qualification remains separate.

## Related issues and PRs

- Ref #2510.
- Depends on merged #3110 for the supervised placement index and recovery.
- Uses merged #3109 and #3115 continuation and independent acceptance contracts.
- Accepted material retrieval is provided by merged #3116 and #3120.
