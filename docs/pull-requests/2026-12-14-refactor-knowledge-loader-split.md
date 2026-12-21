<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(knowledge): split the loader into namespaces of at most three strata

## Overview

`loader.clj` had five strata, so the pre-commit hook refused any edit to it. Rule files
and instruction-file lookup now load from namespaces of their own. Behavior is unchanged.

## Motivation

Issue #2982 reports directory walks that do not end when a link leads back to its own
directory. The walk that reads rules into the knowledge store has that fault, and its fix
needs a file the hook accepts. The fix is a separate PR.

## Layer

Domain: `knowledge`.

## Changes in Detail

1. `loader/rules.clj`: finding `.mdc` files, and loading one or a directory of them.
2. `loader/doc_files.clj`: finding a project's instruction files. Two one-call helpers,
   `descend-ignoring-case` and `keep-unseen-file`, are inlined.
3. `loader/files.clj`: `load-files-from-directory`, which both loaders use.
4. `loader.clj`: keeps markdown loading, `load-rules`, `load-project-docs` and
   `initialize-knowledge-store!`. `load-docs` is gone: it only called `load-project-docs`.
5. `interface.clj`: `load-rules-from-directory` points at its new namespace.

## Testing Plan

1. `loader_test.clj`: two tests now redefine `load-project-docs` where they redefined
   `load-docs`. The rest are unchanged.
2. Two new tests load rules through `load-rules-from-directory`, which no test
   called before. They check each stored rule's name, title, dewey, tags, body and
   origin, and that a missing directory loads nothing.
3. All of the knowledge component's tests.

## Deployment Plan

Merge to main. The component's interface is unchanged.

## Related Issues/PRs

1. #2982: the issue whose last part needs this.

## Checklist

- [x] No behavior change.
- [x] Every file has at most three strata.
