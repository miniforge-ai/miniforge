<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# ci: Open standards bump PRs with the ci-bot-write app

## Overview

The first dispatched run of "Bump Standards" compiled the policy pack, then failed to create its token with a
404. It used the Homebrew app, which is not installed on this repository. This change uses `ci-bot-write`,
which is.

## Changes in Detail

1. The token step in `bump-standards.yml` reads `CI_BOT_WRITE_APPID` and `CI_BOT_WRITE_PEM`.
2. The token covers this repository only and carries `contents: write` and `pull-requests: write`, which
   pushing the branch and opening the pull request need.
3. The header comment names the new app.

`refresh-cost-table.yml` still uses the Homebrew app here and will fail the same way when prices change. It is
left for a separate change.

## Testing Plan

1. The standards dispatch created a `ci-bot-write` token for this repository in
   [run 51986491175](https://github.com/miniforge-ai/miniforge-standards/actions/runs/51986491175), so the app
   is installed here.
2. The app has `contents: write` and `pull_requests: write` in the organization.
3. This workflow does not run on a pull request. A manual run after merge tests it.
