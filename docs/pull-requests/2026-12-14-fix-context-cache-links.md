<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(mcp-context-server): the context cache does not follow a committed link

## Overview

A repository can commit `.miniforge`, or the cache file in it, as a symbolic
link. The context server no longer reads its cache through such a link, nor
writes one there. API surface class 2: a file the server keeps in the
worktree.

## Motivation

Item 1 of #2849. When the server exits, it writes
`.miniforge/context-cache.edn` below the source root, and the next phase's
server reads it. With `.miniforge` committed as a link:

1. The cache went to the link's target, which can be a directory outside the
   worktree.
2. A file planted at the target was read back. Its contents were then served
   to the agent as if they were the repository's files.

## Layer

Adapter, in the `mcp-context-server` base.

## Changes in Detail

1. `context_cache/state.clj`: `persistent-cache-path` gives no path when
   `.miniforge` or the cache file is a link. Loading and saving both ask it,
   so both are skipped. The server logs which entry is the link.
2. `messages/en-US.edn`: that message.

### Decisions

1. The phase still runs, and its cache still works in memory. Only what it
   read is not kept for the next phase.
2. A link above `.miniforge` is allowed. The caller chose that path, not the
   repository.
3. `agent` has the same check for a session's files. The server cannot use
   it, because it starts with few components on its classpath.

## Testing Plan

1. `context_confinement_test.clj`, with `.miniforge` linked to a directory
   outside the worktree, `.miniforge` linked to one inside it, and the cache
   file linked to a file outside. A planted cache is not served, and no file
   changes when the cache is saved.
2. A source root that is itself reached through a link keeps its cache.
3. Five deliberate changes to the new code, one at a time, were each caught
   by a test.

## Deployment Plan

Merge to main. Nothing to configure.

## Related Issues/PRs

1. #2849: the issue. Its second item, the target of a role-file link, has a
   PR of its own.
2. #2842: the same rule for the implementer's session checkpoint.

## Checklist

- [x] Added tests.
- [x] No default behavior changes for a repository without such a link.
