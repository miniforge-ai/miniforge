<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): cap the product archive at the remaining refresh budget

## Overview

Allow a pinned product archive that fits in the unused part of the 32 MB discovery budget.

## Motivation

[Refresh 50534859217](https://github.com/miniforge-ai/miniforge/actions/runs/50534859217/attempts/1)
stopped after 56 requests totaling 15,598,759 bytes. The collector reserved the entire 18 MB
archive limit. The actual archive was 13,512,423 bytes. The same work fit within the budget
but took a second run to publish.

## Changes in detail

Only a disposable archive pinned to a full GitHub commit can use a smaller transfer limit.
Apply the remaining byte allowance to curl. If this allowance cuts a download short, charge
the bytes received, discard the temporary files and report budget exhaustion. Preserve the
host pause for rate limits and transport errors. Keep the 100-request limit and the existing
checks for cached downloads and oversized trees.

## Testing plan

Run the discovery suite, Ruff and strict mypy on the collector. Replay the archived request
ledger in an isolated directory and fetch the same public revision. The combined spend was
29,111,182 bytes. A second check with 4,096 bytes left stopped at 4,096 bytes and retained
only the request ledger. Neither check published data or called a model.

## Deployment plan

The next scheduled or manual refresh uses this change on `main`. No settings or cache migration
are required. A genuinely insufficient allowance still stops the batch.

## Related work

Follow-up to #3064, #3100 and #3131. Base branch is `main`.

## Checklist

- [x] Reproduce the original failure and exercise both outcomes with the pinned public archive.
- [x] Run the discovery tests and static checks.
- [ ] Confirm hosted CI and review on the current commit.
