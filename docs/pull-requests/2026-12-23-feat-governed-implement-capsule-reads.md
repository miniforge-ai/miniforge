<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a governed implement reads nothing of the host worktree outside its gates

## Overview

A step of the governed-mode fix (N11 §6.1), stacked on #3276 (`feat/governed-explore-implement-capsule`). That
PR makes a governed implement load its files in scope from the capsule's checkout, but three more of its steps
read the host worktree, which holds the base, not the checkout the agent edits.

This PR stops all three in a governed run:

1. Implement builds no context pack. The pack indexes the host worktree and carries its files' content and its
   repo map, so a governed task now carries neither.
2. The implementer's capsule session neither reads nor writes the session checkpoint (`.miniforge/session-id`) in
   the host worktree.
3. The curator collects a capsule's files only through its executor. When that finds nothing, it no longer runs
   git on the host at the capsule's path.

The guard still refuses implement: `capsule-safe-phases` does not list it, and its default gates `:format` and
`:stale-references` read the host worktree. The next PR moves those gates and lifts implement. A local run is
unchanged.

## Layer

Application: the implement phase's task building, and the agent's session and curator. Depends on #3276 (open).

## Motivation

Item 2 of #3265's Known Limits 10 lists what implement reads from the host. #3276 fixed its files in scope. This
PR fixes the rest of implement's own reads; the gates come next.

## Changes in Detail

1. `implement-context/resolve-pack-context`: the context's `:execution/pack-context`, else a pack built from the
   worktree, as `build-implement-task` did inline; nil for a governed run (`capsule-checkout/capsule-target`).
   `build-implement-task` calls it.
2. `implementer.session/invoke-implementer-session`: only a host session (no `:capsule?`) reads the checkpoint
   for `:resume` and writes the new session id. A capsule session's `working-dir` is the host worktree, and the
   capsule client already drops `:resume`, since each capsule call has a new HOME
   (`llm-client/call-with-system-prompt`). So the read was unused, and the write changed the host worktree.
3. `curator.pipeline/collect-files+diagnostic`: for a capsule (`evidence/capsule-collection?`: an executor, an
   execute function, an environment and a worktree path), the local git-status source does not run.
   `files-via-executor` and `:collection-mode` use the same check, which each spelled out before.

## Behavior Changes

Each applies to a governed run only. In a local run nothing sets `:execution/execute-fn` and sessions have no
`:capsule?`, so none of the three branches changes.

1. A governed implement task has no `:task/repo-map`, `:task/repo-index` or `:task/context-pack`, and the
   context gets no `:execution/pack-context`.
2. Nothing in the host worktree is read or written for the session checkpoint.
3. A capsule turn whose executor collection finds no files fails with `:curator/no-files-written`. Before, the
   curator fell back to collecting on the host (`git status` and a diff against the base refs) at the path it
   was given. That path is the capsule's workdir, such as `/workspace`, or, when the context has no
   `:execution/capsule-workdir`, the host worktree itself. Either way, files the host held there were collected
   as the agent's.

## Known Limits

1. A governed implementer gets no repo map. Building one in the capsule needs the repo index to list and read
   files through the executor; it reads them from disk today. The implementer can still read the checkout
   through its context server, which runs in the capsule.
2. Implement stays refused by its default gates `:format` (tool configs from the host's `.miniforge/tools`) and
   `:stale-references` (git in the host worktree). An implement configured without them is refused too: the
   guard does not list implement yet.
3. Not validated on a real runtime: the curator test stands the capsule in with an execute function that fails,
   and the checkpoint test stubs the LLM call.

## Testing Plan

### New tests

1. `phase-software-factory.capsule-checkout-test`: `build-implement-task` in a governed run, whose context holds
   a pack with a repo map, gives a task with no repo map and builds no pack. The same context as a host run
   takes the context's pack, and without one builds a pack from the host worktree.
2. `agent.implementer-test`, `test-only-a-host-session-uses-the-session-checkpoint`: with a checkpoint in the working
   directory, a capsule session calls the LLM without `:resume` and leaves the checkpoint as it was; a host
   session resumes it and records the new id.
3. `agent.curator-test`, `test-curate-reads-a-capsule-only-through-its-executor`: a dirty git worktree on the host at
   the capsule's path, and an executor that fails, give `:curator/no-files-written` with collection mode
   `:capsule`. The executor was called.

### Counts

1. Under babashka, the namespaces of #3276's Counts plus `agent.curator-test` and `agent.implementer-test`: 186
   tests, 859 assertions, 0 failures.
2. 6 mutants, all killed: the capsule session reading or writing the checkpoint; the curator's host fallback
   for a capsule, or its mode reported as `:local`; a governed run taking the pack; `build-implement-task`
   building the pack inline as before.
3. On the JVM, the same namespaces plus `governed-guard-registry-test` and `plan-test`: 231 tests, 1042
   assertions, 0 failures.
4. The agent and phase-software-factory bricks under babashka fail the same tests as on #3276's head (1 and 35
   errors, from tests that need the JVM).
5. After merging #3276 (with main): item 1's namespaces under babashka, 188 tests, 865 assertions, 0 failures.
   On the JVM, every `release*-test` of phase-software-factory, `capsule-checkout-test`, every gate test
   namespace, `file-context-test`, `explore-test`, `implement-test`, `review-artifact-resolution-test`,
   `verify-test`, `governed-host-reads-test`, `governed-guard-registry-test`, `curator-test` and
   `implementer-test`, 47 namespaces: 611 tests, 2783 assertions, 0 failures.

## Size

`bb pr-budget`: 133/600, against #3276's head.

## Deployment Plan

No config change. Governed mode is opt-in (`--execution-mode governed`); a local run is unchanged.

## Related Issues/PRs

1. #3265: runs a governed run's agent CLI in its capsule; this fixes the rest of implement's own reads in item 2
   of its Known Limits 10.
2. #3276: explore's and implement's files in scope come from the capsule.
3. Next: the `:stale-references` and `:format` gates run in the capsule, and the guard allows implement.

## Checklist

1. [x] No branch on runtime kind; the capsule is read only through the executor's own execute function.
2. [x] A local run takes the same branches as before in all three places.
3. [x] Tests ship with the code; each new check has a mutant (Counts 2).
