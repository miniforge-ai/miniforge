<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(workflow-resume): cite the fix, not a work spec main never had

## Overview

Two comments in `workflow-resume` cite
`work/in-flight-pr-registry.spec.edn`. Main has never had that file. It
was committed only on a local branch, `chris/in-flight-pr-registry-spec`,
which was never pushed as a PR. This PR rewrites both comments. They
still name the dogfood run where the bug showed up, workflow a92b2c97 on
2026-05-22, and the spec title it ran. They now cite the fix, #967,
instead of the missing path. No code changes.

## Motivation

The comments record where a bug was found. Before #967,
`resolve-workflow-identity` turned a spec's `:name` into a keyword
unconditionally, so the title "In-flight PR / branch / task-claim
registry" became an unloadable workflow type. A reader who follows the
cited path finds nothing.

Two fixes were possible:

1. Add the spec from the local branch, so the path resolves.
2. Rewrite the citation.

This PR takes the second, because adding the spec would put work on
main that nobody has planned:

1. The spec describes a `pr-registry` component, an L1/L2/L3 cache over
   Datalevin and GitHub, a task-claim FSM and intent-hash dedup. None of
   it is on main. No `components/pr-registry` exists, and no code
   claims tasks or deduplicates PRs by intent. As a file in `work/` it
   would be an active task list that the factory can pick up
   (`work/README.md`), so adding it schedules that work. Whether to do so
   is a product decision, not a citation fix.
2. It breaks the rules in `agents.md` for work specs. It cites line
   numbers, such as `pr-sync/core.clj:220-245` and
   `release-executor/sandbox.clj:205`. It names paths main does not
   have: `dag_executor/orchestrator.clj` and
   `work/autonomous-pr-shepherd.spec.edn`. It also points to agent
   memory files outside the repository. Adding it would need a rewrite
   first.

The citation does not need the spec. The run id, the date and the title
are enough to explain the regression test, and #967 is where the
behavior changed.

## Changes in Detail

| File | Change |
|------|--------|
| `workflow-resume/src/.../core.clj` | `resolve-workflow-identity` docstring: the observation cites workflow a92b2c97 and #967, not the missing spec path. |
| `workflow-resume/test/.../core_test.clj` | The comment on `resolve-workflow-identity-rejects-non-identifier-name-test`: the same change. |

## Testing Plan

Comment and docstring text only. clj-kondo reports nothing on both
files, and `bb lint:stratum-files` passes on them. Outside
`docs/pull-requests/`, `git grep in-flight-pr-registry.spec.edn` finds
nothing after this change.

## Deployment Plan

None.

## Related Issues/PRs

1. #967: rejected a non-identifier `:name` when resolving the workflow
   type. Both comments describe this fix.
2. The spec and a planner retry-limit change
   (`chris/planner-retry-timeout-bump`, no PR) exist only on branches.
   That planner change's comment also cites the missing spec, so landing
   it later needs the same rewrite.

## Checklist

- [x] No code changed
- [x] No code or comment cites the missing spec path
- [x] clj-kondo clean on the changed files
