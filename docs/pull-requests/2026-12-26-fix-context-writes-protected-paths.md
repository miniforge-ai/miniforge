<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(mcp-context-server): context writes refuse git metadata and managed config

## Overview

`context_write` and `context_edit` now refuse git metadata and the config files the tool policy protects, whichever
agent CLI calls them.

## Motivation

A Claude session's hook checks the path of each call. Cursor runs no such hook (#2936), and the server checked only
that a path stays inside the worktree.

## Changes in Detail

1. `context_cache/protected.clj`, new: `protected?`. It refuses a `.git` component in any letter case, git's dir,
   common dir and hooks dir as git names them, the git dir of a repository nested in the worktree, and the policy's
   protected paths, each by its own name or through a link, whether or not the link's target exists. A config
   directory counts in any letter case, as the policy's patterns do. A dangling link out of the worktree is refused
   too, and so is the write that would complete a new git dir (`git-dir-marks`).
2. `context_cache.clj`: `with-write-target` asks it before each write.
3. `bases/mcp-context-server/bb.edn`: the agent component's resources, for config/agent/tool-policy.edn. It is a
   path, not a dependency, so nothing is resolved at start.

## Known Limits

1. When git cannot read the repository, every write is refused, as under the Claude hook. So it is when git does not
   answer in ten seconds, or a config directory cannot be listed.
2. The hook also refuses an untracked file that a link inside the git dir leads to. The server does not.
3. The worktree is not searched for nested repositories, since each write would read all of it. A git dir is known by
   what is in it. So a nested repository's hooks dir that core.hooksPath names elsewhere, and a `gitdir:` file that a
   nested `.git` links to from another directory, are not protected. A checkout brings neither: git tracks no path
   named `.git`, and no config.
4. Cursor's own write tool and its shell are unchanged.
5. Codex still gets neither tool.

## Testing Plan

`context_protected_test`, new: each protected path by name, absolute path and link; a hooks dir and a git dir by
other names; a linked worktree; and the files beside them, which are still written.

## Deployment Plan

None. A session that starts after the merge has the change.

## Related Issues/PRs

1. #2936: the second half, `context_write` refusing agent config paths for every role.
2. #3395 adds a protected path to the tool policy. The server reads the policy, so it follows.

## Checklist

- [x] Tests added, and seen to fail without the change
- [ ] Run under Babashka, and the full suite, on CI
