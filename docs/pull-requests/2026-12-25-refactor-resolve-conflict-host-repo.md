<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor: the conflict resolver no longer takes a host repo

## Overview

`resolve-conflict!` had a `:host-repo` option that it never read. The option is gone, and so
is every place that passed it.

## Motivation

The option has been unused since #778. Its docstring still described it, two callers and six
tests passed it, and a comment explained which path to give. clj-kondo warned about the
unused binding.

## Layer

Application: the `workflow` and `pr-lifecycle` components.

## Changes in Detail

1. `merge_resolution.clj`: `resolve-conflict!` drops the binding and its docstring entry.
   What that entry said about reading the resolution commit moves to `:worktree-path`.
2. `dag_merge_attempt.clj` and `conflict_resolution.clj` no longer pass the option.
3. `merge_resolution_test.clj`: the `*repo*` var held only that option's value, so it goes
   too.

## Testing Plan

1. `conflict_resolution_test.clj` now requires the exact keys that the resolver reads:
   `:conflict-input`, `:worktree-path` and `:task-id`.
2. The resolver's and the merge's own tests pass otherwise unchanged.

## Deployment Plan

Merge to main. No configuration changes. An outside caller that still passes `:host-repo`
is not affected, because the resolver ignores keys it does not know.

## Related Issues/PRs

1. #778: made the option unused.
2. #3418: where the warning was noticed.

## Checklist

- [x] Updated tests.
- [x] Updated docstrings.
