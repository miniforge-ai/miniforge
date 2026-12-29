<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# ci: Update one standards bump pull request in place

## Overview

The standards bump workflow named its branch after the standards commit, so each standards push opened another
pull request beside the unmerged ones. It now uses one branch, `auto/bump-standards`, and updates the open pull
request.

## Changes in Detail

- `bump-standards.yml` pushes to `auto/bump-standards` with `main` as the base.
- A newer run cancels an older one, because all runs now write to the same branch.
- A run always starts from `main`, so a manual run from another branch cannot put that branch's commits in the
  shared pull request.
- The concurrency rule is on the bump job, so a cancelled bump does not cancel the alert job.
- A standards event now takes the latest standards `main`, not the commit named in the event. Rerunning an old
  event would otherwise move the shared branch back. The manual `sha` input still pins a chosen commit.

The title, commit message and body still name the standards commit.

## Testing Plan

1. The workflow file parses as YAML, and the parsed branch, base and concurrency values were checked.
2. `thesium` already uses this branch setup. Its first run opened `thesium#693` on 2026-12-28.
3. Updating an open pull request in place is not tested yet. The next two standards pushes with a pull request
   left open will show it.
