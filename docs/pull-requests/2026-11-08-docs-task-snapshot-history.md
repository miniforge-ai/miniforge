<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs: Design for a task snapshot history outside the agent's reach

## Overview

Adds `docs/design/task-snapshot-history.md`, a design with no code. It covers a per-task git snapshot store that
the platform owns, kept in a git dir outside the task worktree. Each task gets a baseline, phase and final snapshot,
and restore goes by a verified SHA. It adapts PAODO-Workspaces' workspace git-versioning ADR to miniforge's linked
worktrees.

## Layer

Documentation. Base branch: `main`. Depends on nothing.

## Motivation

A 2026-11-08 review of PAODO-Workspaces against miniforge flagged that the agent can change the git history of a
local-mode task run. It also found that `host-git-guard` only reports shared-`.git` changes after the fact. The
design records four decisions:

1. The store sits beside linked worktrees, not a switch to clones.
2. Snapshots feed a new N3 event, a resume and rewind restore (N2-delta §8), and an N6 evidence field.
3. Governed capsules are left out for now. A governed run's agent still edits the host worktree, so that worktree
   keeps its snapshots until the agent runs inside the capsule (N11 §6.1).
4. Repack at release, with checkpoint-aligned retention.

## Changes in Detail

`docs/design/task-snapshot-history.md` holds the problem, the reachability model, the store layout and the snapshot
points. It also holds the executor wiring, the four decisions, an eight-PR implementation plan by stratum, and
follow-ups found while tracing.

## Findings recorded in the doc

1. A `--from-phase` rewind restored the latest phase's work. Every phase overwrites the one bundle, and
   `restore-from-bundle!` fetches its branch tip; the kept phase's `:workspace/commit-sha` was ignored. #2477 has since
   fixed this, and the doc says so.
2. `host-git-guard` did not watch code-execution config keys. `git config core.hooksPath` run in a linked worktree
   writes the host's `.git/config`. #2476 has since fixed this, and the doc says so.

## Testing Plan

No code. Every claim about current behaviour was checked against `main` at `ea407dfc3`. On 2026-12-03 the doc was
checked again against `main` at `ed0986fe7`. Every file and function it names still exists. Two findings had been fixed
by #2476 and #2527, and the doc now records that. The rewind finding held then; #2477 has since fixed it, and the doc
records that too. Review on that `main` found four more facts, each checked in the code. The governed implementer still
works in the host worktree. An SSH clone uses the image's key. `copy-from-container` already has a 64 MiB ceiling. Store
metadata needs a check before every operation, not only at acquire and restore.

The git mechanics the design relies on were tested in a scratch repo with git 2.48.1:

1. `add --all --force` with `core.excludesFile=/dev/null` keeps ignored files, skips the worktree's `.git` file,
   and stores a nested repo as a gitlink.
2. `info/attributes` keeps the bytes on disk; without it, a work tree with `text=auto eol=crlf` was stored as LF.
3. `reset --hard` restores exactly, both in place and into a fresh worktree, but it moves the store's branch. So the
   design restores with `read-tree -u --reset` under a temporary index, which also restores exactly and leaves the
   branch in place.
4. An inherited `GIT_INDEX_FILE` overrides an explicit `--git-dir`.
5. `git --git-dir <dir> init` writes `core.bare=true`, and `--work-tree` still works for add and commit.
6. A nested repo with an uncommitted change is stored as its HEAD commit only, and a restore into an empty
   directory leaves it empty. The design states this limit.
7. `fsck --strict --no-dangling <sha>` exits 2 for a missing blob and 3 for a corrupted one.
8. A `commondir` file in the store redirects git to another repo's config even with an explicit `--git-dir`.
   Setting `GIT_COMMON_DIR` to the store overrides it.
9. A `0600` file restored under `umask 022` comes back `0644`; under `umask 077` it stays `0600`.

Snapshot cost was measured on this checkout.

## Deployment Plan

None. A docs-only change.

## Related Issues/PRs

- PAODO-Workspaces `doc/adr/accepted/platform/adr-workspace-git-versioning.md` (reviewed at `1b35459`).
- `components/dag-executor/src/ai/miniforge/dag_executor/host_git_guard.clj` (the detector this complements).

## Checklist

- [x] Design names the files each later PR touches
- [x] Claims checked against current code
- [x] markdownlint clean
- [x] Copilot review addressed
