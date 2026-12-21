<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment): a failed call's receipt says when the ledger did not record its end

## Overview

When a leased call fails and the ledger then refuses to record that it ended, the
call's receipt now says so. Closes #2938.

## Motivation

A leased call is recorded on its ledger entry while it runs. When that record cannot be
cleared, it stays, and a later cancel reports an uncertain drain although nothing is
running. For a call that succeeded, the receipt gives the ledger's reason. For a call
that failed, it gave only the call's own failure, so nothing explained the cancel.

## Layer

Domain: `agent-environment`.

## Changes in Detail

1. `lifecycle/support.clj`: `uncleared` marks a failed call whose end the ledger did not
   record.
2. `controller.clj`: `finish!` adds the step `:step/call-end-recorded`, uncertain, as
   the receipt's last step. It decides the outcome from the call's own steps first, so
   the call's outcome and reason stay as they were.

### Decisions

1. The issue names the write that clears the record. A call whose end the provider did
   not see has another write instead, which marks the record. When that one is
   refused, a confirmed stop cannot end the call in the ledger either. It gets the same
   step.
2. The mark is metadata on the result, as a key withdrawal's outcome already is. The
   caller gets the same failure as before.
3. A call that succeeded keeps its receipt: the ledger's anomaly already replaces its
   value.

## Testing Plan

1. `admissions_test.clj`: six failed calls (an exec that fails, is refused or has its
   end unseen, a write, a read and a persist), each with a ledger that records the end
   and one that does not. The result, outcome and reason are the same, and the receipt
   has that one step more.
2. `judge_test.clj`: the same for a judge whose check failed.
3. `namespace_key_test.clj`: a judge refused after its key was withdrawn shows both
   steps and stays refused.
4. 16 mutations of the changed lines, all caught.

## Deployment Plan

Merge to main. Receipts gain a step only in this case. Nothing in the workspace reads
receipt steps by name.

## Related Issues/PRs

1. #2938: the issue.
2. #2852: its review found this, and records it as Known Limit 3.

## Checklist

- [x] Added or updated tests.
- [x] No change to a call whose end the ledger records.
