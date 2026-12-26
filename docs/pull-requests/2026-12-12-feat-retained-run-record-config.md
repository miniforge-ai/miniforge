<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(execution-grant): configure retained run record limits

## Overview

Define the deployer-owned EDN settings for the retained run authority
worker. Reuse the storage port's existing bounds instead of defining a
second validation contract.

## Changes in detail

The packaged resource preserves the proposed 64 KiB, 5 s operation, and
1 s cleanup budgets. Deployers can place an adjusted
`config/execution-grant/retained-run-record.edn` before the packaged
resource on the trusted host classpath. Validate the closed map when the
kernel loads it. Malformed or out-of-bounds contents fail closed.

Neither workflow input nor repository configuration selects the resource.
This prerequisite does not change existing storage or grant behavior.
The retained kernel in #2861 consumes the validated budget after this lands.

## Testing plan

Check the packaged and alternate deployment data and reject missing,
nonpositive, or out-of-range values. Verify runtime compatibility,
Polylith, the normal PR checks, and both Copilot reviews.

## Deployment plan

Merge to `main` before wiring the retained kernel. No provider calls
or storage path changes.
