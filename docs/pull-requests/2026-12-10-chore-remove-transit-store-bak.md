<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(artifact): remove a tracked backup file from src

## Overview

Deletes `components/artifact/src/ai/miniforge/artifact/transit_store.clj.bak`.

## Motivation

The file has been tracked since #65. Nothing loads it: its extension is
not `.clj`, and no file names it. The live Transit store is
`protocols/records/transit_store.clj` and `protocols/impl/transit_store.clj`.
A copy kept beside the code is dead code under the no-dead-code standard,
and git history keeps the old version.

## Changes in Detail

1. The `.bak` file is deleted. No other file changes.

## Testing Plan

1. `git grep transit_store.clj.bak` finds nothing outside this doc.
2. No `.bak`, `.orig` or `.old` file is left tracked.

## Deployment Plan

None.

## Related Issues/PRs

1. Found while checking the artifact stores for #2734's contract.

## Checklist

- [x] Nothing references the deleted file
