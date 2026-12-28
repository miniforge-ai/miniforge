<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs: lead the README with governance and correct its claims

## Overview

The README now opens with what Miniforge governs, its known limits, and then the
spec-to-pull-request workflow that runs under those controls. This matches
[miniforge.ai](https://miniforge.ai/governance).

## Motivation

The README described an autonomous software factory and barely mentioned the
controls. Several of its claims were also not true of the code.

## Changes in Detail

### Claims removed or corrected in `readme.md`

1. "Fixes feedback, merges when ready." `workflow.observe-phase` starts the
   monitor with `:execution/generate-fn`, which nothing sets, so the handlers
   skip every change request and question. `mf pr monitor` has the same gap
   (miniforge-ai/miniforge#2263). Nothing merges (miniforge-ai/miniforge#2750).
2. "Any meta-agent can halt the factory floor." `workflow.monitoring` can build
   one supervisor, the progress monitor, and throws on any other id. The test
   quality, conflict, resource and evidence agents in the diagram do not exist.
3. "All decisions produce evidence bundles." Nothing outside the evidence-bundle
   component calls its workflow integration. A software development run writes
   the event record instead.
4. "Token, cost, and time limits are hard stops at every level." Phase token and
   time budgets are declared but never read, and the workflow passes no budget
   to the DAG scheduler. The README now lists the limits that stop a run.
5. "Policy packs are the sole extension point" and "policy gates govern every
   transition." Workflows, gates and backends also extend Miniforge, packs a
   user adds cannot block, and Explore has no gate.
6. "Hundreds of PRs merged." A search for merged PRs on `mf/` branches finds 66.
   The README links the search instead of stating a number.
7. A container runtime was listed as required. The default local mode uses a git
   worktree and no container.

### Left out on purpose

`mf pr respond` is not recommended. It runs each fix in a new task worktree on
its own branch (`worktree.provision`), and nothing brings that branch into the
pull request before the push. It also replies and resolves the threads before
it pushes. This needs a code fix in its own pull request.

### Added to `readme.md`

1. What each phase checks, the limits that stop a run, and what happens after
   the pull request opens. A rate limit ends the run unless it hits a task in
   the task DAG, which waits, moves to another allowed backend or checkpoints
   (`runner-phase-step/execute-phase`, `execution-dag/dag-skip-reason`,
   `dag-rate-limit`).
2. Known limits, including that a governed run refuses to start an agent CLI
   (miniforge-ai/miniforge#2847) and so cannot complete yet. Only Claude Code
   and OpenCode hold file tools to the task's worktree; Cursor's permission file
   sets no path limit (`cursor-permission-deny`, `cursor-permission-role-deny`).

### Linked docs that repeated the same claims

1. `docs/user-guide/phases.md`: the Observe section, and how a run fails. A
   failed check follows `:on-fail` without using the phase's own retries
   (`verify/leave-verify`, `state-transitions/failure-transition`). The redirect
   limits are the ones miniforge-ai/miniforge#3055 set for every phase. A plan
   that reports the spec already satisfied no longer skips to done
   (miniforge-ai/miniforge#2826). Rate limits are listed apart from other
   provider errors, as in the README.
2. `docs/demo.md`: one line about evidence bundles.
3. `docs/quickstart.md`: governed mode cannot complete a run yet.

The install steps, spec example and configuration section are unchanged, apart
from the container prerequisite and the wording of the `mf doctor` sentence.

## Testing Plan

1. Each claim in the new text was traced to source on `ccf7eb81c`, and the
   governed mode claims on `39f2b0012`. After merging `main` at `722c1b8dc`,
   `f16ac2d7d` and `57632f325`, the claims its changes touch were traced again.
   On `57632f325` the release sentence follows miniforge-ai/miniforge#3132, and
   the lines on a plan's tasks follow miniforge-ai/miniforge#3206 and #3220. That
   is a reading of the code; no workflow was run.
2. `markdownlint` passes on every changed file.
3. Every relative link resolves, and every external link returns 200. The one
   exception is claude.ai, which answers scripts with 403; that link is
   unchanged.

## Deployment Plan

None. The GitHub repository description changes after merge to match.

## Related Issues/PRs

1. miniforge-ai/miniforge-website#4, the website change this follows.
2. miniforge-ai/miniforge#2263 and #2750, the open work the README links.
3. miniforge-ai/miniforge#2847, which makes a governed run refuse to start an
   agent CLI on the host.

## Checklist

- [x] Claims traced to source
- [x] Links checked
- [x] Markdown lint
