<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(workflow): split merge-resolution into three-layer namespaces

## Overview

`workflow/merge_resolution.clj` has no Layer headings, so stratum-lint
skips it on main. Staging it runs the pre-commit `stratum-lint --fix`,
which adds headings and regroups its definitions into four layers. The
post-fix lint then reports SL003 and blocks the commit. This PR moves
the tuning defaults and the prompt builders into two subnamespaces, so
the file autofixes to three layers. Behavior does not change.

## Layer

Domain (workflow component internals). Base branch: `main`.

## Depends on

Nothing. The follow-up that makes the merge-resolution curator scan only
the merge's conflicted files depends on this PR, because it edits
`run-curator-check` and `resolve-conflict!` in this file.

## Motivation

Every merge worktree of this repo reports
`components/web-dashboard/resources/public/js/htmx-ws.js` as conflicted.
Its line 3 is a `====` comment banner, and the curator scans the whole
worktree for marker-like lines. So the DAG multi-parent resolution loop
always ends in `:curator/recurring-conflict`, whatever the agent does.
The fix must edit `merge_resolution.clj`, and no commit can stage that
file until it fits the three-layer budget. A commit could pass only with
`MINIFORGE_STRATUM_BUDGET_MODE=warn`, which needs operator approval.

`--fix` puts the file at four layers because of two chains:

- `resolution-defaults-path` → `resolution-defaults` → `default-budget`
  (and `min-stagnation-cap`, `no-recurrence-count`) → `resolve-conflict!`
- `format-parent-line` / `format-conflict-line` → `build-resolution-prompt`
  → `build-resolution-task` → `agent-driven-edit-fn`

## Changes in Detail

Each namespace is one vocabulary, built on the ones below it:

| Namespace | Layers | Holds |
|-----------|--------|-------|
| `merge-resolution.config` | 3 | `resolution-defaults-path`, `resolution-defaults`, `default-budget`, `min-stagnation-cap`, `no-recurrence-count` |
| `merge-resolution.prompt` | 3 | `format-parent-line`, `format-conflict-line`, `read-conflict-file`, `build-resolution-prompt`, `build-resolution-task` |
| `merge-resolution` | 3 | The stub agent and verify, `agent-driven-edit-fn`, the anomaly and result factories, the git and curator helpers, `commit-resolution!`, `terminal-result`, `resolve-conflict!` |

Namespace dependencies: `merge-resolution` requires
`merge-resolution.config` and `merge-resolution.prompt`. Neither of
those requires anything in the workflow component except `messages`
(the prompt builders). Nothing points back up. The subnamespace layout
follows rule 210's split strategy for related functions, as
`agent/curator/` does.

Function bodies are copied unchanged. Calls into a moved function gain
the namespace alias. Other edits:

- Functions now called from another namespace became public:
  `default-budget`, `min-stagnation-cap`, `no-recurrence-count` and
  `build-resolution-task`.
- Two docstrings changed. `resolution-defaults` said it loads "at
  namespace load"; it is a `delay`, so it now says "on first use".
  `resolve-conflict!` names `config/default-budget` as the `:budget`
  default.
- The prompt section comment is replaced by a three-line
  `merge-resolution.prompt` ns docstring that states the current
  contract (rule 600). Its stage history is dropped, including the
  stale claim that `agent-driven-edit-fn` lands "in a follow-up slice".
- The agent-invocation section comment says the task comes from
  `merge-resolution.prompt` instead of "built above".
- `merge-resolution-defaults.edn` names `merge-resolution.config` as
  its reader, and says it is read on first use.
- `--fix` added Layer headings and `^{:stratum N}` metadata to
  `merge_resolution.clj` and `merge_resolution_agent_test.clj`, and
  regrouped their definitions. In the test file, the "Pure-data: task
  builder" heading was moved back above the task-builder tests by hand
  (`--fix` had left it above `write-file!`); a second `--fix` leaves the
  file unchanged.
- The moved bodies keep their existing map-literal shape (for example
  `build-resolution-task` computes values inside its map literal, which
  rule 210 now discourages). Reshaping them here would break the
  form-by-form check below.
- `read-conflict-file` keeps its plain `try`. The move does not edit the
  catch, and rule 211 lets legacy `try` sites wait.
- The `merge-resolution` namespace docstring is unchanged.

### Commit sequence

Commits must stay under 200 reportable lines, and a commit that stages
`merge_resolution.clj` must leave it at three layers or fewer. The
switch-over alone is 171 reportable lines, so the PR lands in steps:

1. Add `merge-resolution.config` and `merge-resolution.prompt` as
   copies. `merge_resolution.clj` is unchanged.
2. `merge-resolution-agent-test` tests the prompt builders through
   `merge-resolution.prompt`, and pins the default-budget fallback in
   `agent-driven-edit-fn`.
3. `merge-resolution` calls the new namespaces and drops its copies.
4. Review fixes: the prompt ns docstring meets rule 600's length limit,
   and the default-budget assertion builds its expected line from the
   message catalog and `config/default-budget` instead of literals.

Each commit compiles, passes lint, and passes the tests listed below.
The PR as a whole has 344 reportable lines.

## Testing Plan

Behavior does not change, so no existing assertion changes (rule 716).
Moved code is reviewed as new code (rule 720, obligation 6):

- Every top-level `def`/`defn` of the old file equals one in the three
  namespaces after mapping `defn-` to `defn`, dropping the
  `config/` and `prompt/` alias prefixes, and ignoring docstrings. The
  only docstring changes are the two listed above.
- `agent-driven-edit-fn` now reaches the budget through
  `config/default-budget`, and no test pinned that fallback. A new
  assertion in `agent-driven-edit-fn-invokes-implementer-with-task-test`
  checks that, when no `:max-iterations` is given, the prompt carries
  the first-attempt iteration line for the configured default cap. It
  builds the expected line from the same message key the prompt uses.
  Replacing the fallback with a literal budget of 7 fails it.
- `resolve-conflict!` reads all three config accessors. A nil from any
  of them throws in the loop, and the existing loop tests run with the
  default budget and stagnation cap.
- The prompt builders keep their tests (all sections, iteration
  numbering, task shape, a missing conflicted file is skipped). The
  unreadable-file and slurp-exception branches of `read-conflict-file`
  stay untested: a root-run test can read any file.

Run on the JVM: `merge-resolution-test`, `merge-resolution-agent-test`,
`dag-monitor-test`, `dag-monitor-cancel-test`,
`merge-parent-branches-integration-test` and `interface-test` pass
(41 tests, 142 assertions).

stratum-lint reports nothing for the three namespaces or the test file,
and `--fix` leaves them unchanged. clj-kondo reports no errors. Its one
warning, the unused `host-repo` binding in `resolve-conflict!`, is on
main too.

## Deployment Plan

No deployment. Internal namespaces only; the component interface is
unchanged.

## Related Issues/PRs

- #2692 split `configurable` the same way.
- Follow-up: the merge-resolution curator scans only the files the merge
  left conflicted.

## Checklist

- [x] Each namespace at most three layers; stratum-lint clean
- [x] Function bodies unchanged; only call-site aliases, visibility and two docstrings differ
- [x] Default-budget fallback pinned by a test
- [x] Each commit under 200 reportable lines; PR under 600
- [x] `bb pre-commit` passes for each commit
- [ ] CI green
- [ ] Copilot review addressed
