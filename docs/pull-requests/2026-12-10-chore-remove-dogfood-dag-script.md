<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: remove the unused dogfood-dag script

## Overview

Deletes `scripts/dogfood-dag.clj`.

## Motivation

The script printed a dry-run summary of a DAG read from
`dogfood-tasks.edn` and said full execution needed an LLM backend "wired
into task-executor". Nothing runs it: no bb task names it, and the `bb
dogfood` tasks load `tasks/dogfood.clj`. The 2026-04-22 dogfood CLI fix
replaced its shell-out path. Its default input, `dogfood-tasks.edn`, is no
longer at the repository root, so running it fails at once. The
task-executor component it mentions is being removed in #2747.

Unused code is deleted under the no-dead-code standard; git history keeps
it.

## Changes in Detail

1. `scripts/dogfood-dag.clj` is deleted. No other file changes.

## Testing Plan

1. `git grep dogfood-dag` finds only PR docs.
2. `bb tasks` still lists the `dogfood`, `dogfood:check` and
   `dogfood:dry-run` tasks.

## Deployment Plan

None.

## Related Issues/PRs

1. Found while checking references for #2739 (PR #2747).

## Checklist

- [x] Nothing runs or names the deleted script
