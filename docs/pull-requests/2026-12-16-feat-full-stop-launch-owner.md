<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(file-durability): serialize guarded handoffs with a Clojure agent

## Overview

A place in line is not permission to send. One agent orders local handoffs
across all roots. A Java whole-file lock excludes competing processes.
A short transaction orders the final claim against withdrawal and local stop.

## Motivation

Two names can identify one lock file. Closing a second descriptor in the same
process can drop the first lock. A child holding the lock instead could die
before the parent starts the request. Neither a queue nor a pathname alone
protects the handoff.

## Changes in detail

One permit covers each active or waiting turn, with two permits total. Return
busy on saturation, reentry or coordinator failure. A ticket carries the run ID,
deadline, reply promise and phase ref. The host supplies the same stop ref for
every local caller on that run. Stop does not pass through the launch queue.

Start the pinned worker and check readiness before opening the lock. The
sending process takes the whole-file lock and verifies ownership against the
original receipt. Only then request a private read-only snapshot. The worker
cannot use this request to create a lock, publish bytes or grant permission.

Recheck the root and ownership around trusted preparation. The adapter must
verify the fresh record, identity, attempt, policy, grant and revocation. It
returns a zero-argument handoff, not a response. Claim the pending ticket in
STM, protecting the stop read with ensure. Run the handoff once outside STM,
still under the lock. Release the lock before waiting for a provider response.

If withdrawal wins, the ticket cannot send. A timeout, interruption or lost
reply after claim means possible submission. Reconcile before retrying.
Do not replace a stuck sender, replay a failed mailbox or release the root
while the sender may still use it.

## Testing plan

Retain substitution, alias, independent publication, missing receipt, legacy
stop and released-root cases. Drop ownership during preparation and verify no
handoff. Reject public snapshots and worker writes disguised as snapshots.
Test capacity, interruption, expiry, stop, claim and lost replies. Verify on
Java 21 and Babashka on Linux x86-64, Linux ARM64 and Darwin. Each
Linux job checks both the runner and kernel architecture before the
same storage suite. These checks do not qualify deployment storage.
Throw structured data after claim. Require an uncertain outcome and a
successful independent handoff on the same sender.

## Deployment plan

Depends on #3112 and its [offline upgrade checklist](../../CHANGELOG.md#durable-run-fence-upgrades).
No mixed writers, online rebinding or live rollout. The maintainer reports no
deployed writers under their control. Other installations must verify their
own inventory. This storage boundary neither launches a workload on its own
nor proves durable stop or containment.

## Related PRs

PR #3140 retains attempt ownership. #3094 connects the trusted dispatch adapter.

## Checklist

Require current-head CI and both Copilot reviews before merge.
