<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# ci: Open cost table PRs with the ci-bot-write app

## Overview

"Refresh cost-table" creates its token from the Homebrew app, which is not installed on this repository.
"Bump Standards" used the same app and failed with a 404 for that reason. The refresh creates a token only
when prices change, so recent runs skipped the step and passed. This change uses `ci-bot-write`.

## Changes in Detail

1. The token step in `refresh-cost-table.yml` reads `CI_BOT_WRITE_APPID` and `CI_BOT_WRITE_PEM`.
2. The token covers this repository only and carries `contents: write` and `pull-requests: write`, which
   pushing the branch and opening the pull request need.

## Testing Plan

1. "Bump Standards" opened #3526 with the same app, permissions and token action.
2. This workflow does not run on a pull request, and it reaches the token step only when upstream prices
   differ from the table. The first run with changed prices is its first full test.
