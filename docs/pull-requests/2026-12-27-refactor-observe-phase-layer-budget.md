<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(workflow): the observe phase's namespace fits the three-layer budget

## Overview

`ai.miniforge.workflow.observe-phase` had five layers. Its config and its worklist code move to two new namespaces,
unchanged. The phase namespace and each new one now have three layers.

## Motivation

`bb lint:stratum`, which the pre-commit hook runs over the staged Clojure files, rejects a namespace with more than
three layers (SL003). So no change to `observe_phase.clj` could be committed. Dogfood run `96ba417e` (2026-12-27)
implemented `work/observe-own-prs.spec.edn` in that file, passed its implement and verify phases, and could not
commit.

## Changes in Detail

1. `observe_phase/config.clj` is new, `ai.miniforge.workflow.observe-phase.config`. It holds the schemas
   `ObservePhaseDefaults`, `ObserveMonitorConfig` and `ObservePhaseConfig`, with `validate!`, `load-monitor-defaults`,
   `present-overrides`, `resolve-monitor-config` and `load-observe-phase-config`.
2. `observe_phase/worklist.clj` is new, `ai.miniforge.workflow.observe-phase.worklist`. It holds `ms-per-second`,
   `pr-url->repo`, `remote-origin-url`, `pr-info->worklist-entry` and `try-persist-worklist!`.
3. `observe_phase.clj` keeps `default-config`, `resolve-pr-infos`, `enter-observe`, `leave-observe`, `error-observe`,
   the `:observe` interceptor method and the `phase/register-phase-defaults!` call.
4. Each moved definition keeps its name, arguments, docstring and body. Three are now public, because another
   namespace calls them: `resolve-monitor-config`, `load-observe-phase-config` and `try-persist-worklist!`.
5. `default-config` and `enter-observe` call the moved definitions through the new namespaces. Nothing else in them
   changes.
6. The Rich Comment's worklist examples move with the worklist code.
7. `observe_phase_test.clj` names each moved definition in its new namespace. The five `ns-resolve` calls become
   var quotes. No assertion changes.
8. The test file's definitions carry the `:stratum` metadata stratum-lint reads, and three tests sit under the
   Layer 0 heading. That is the layout stratum-lint's autofix keeps: run over the staged file, it changes nothing.
9. `work/observe-phase-layer-budget.spec.edn`, the spec this change carries out, moves to `work/done/`.
10. `work/observe-own-prs.spec.edn` is no longer blocked. Its constraint on `ObserveMonitorConfig` names the
    schema's new namespace.
11. `work/QUEUE.md` is regenerated.

## Commit Budget

The commit holds 494 reportable lines, over the 200 the commit budget allows, and is made with
`MINIFORGE_COMMIT_BUDGET_OVERRIDE`. The whole PR is under the PR budget of 600.

The lines are definitions moved unchanged. The move cannot be made in smaller commits: with the config moved and the
worklist left, or the other way round, `observe_phase.clj` still has five layers, and the hook's stratum-lint rejects
a commit that touches it.

## Testing Plan

1. `observe-phase-test` passes with 12 tests and 73 assertions, the counts it has on `main`.
2. `bb lint:stratum` over the four staged Clojure files reports nothing. On `main` it reports
   `SL003 file uses 5 distinct layers (max 3)` for `observe_phase.clj`.
3. Loading `ai.miniforge.workflow.observe-phase` registers the `:observe` phase defaults as before:
   `{:agent :default, :gates [], :budget {:tokens 0, :iterations 1, :time-seconds 259200}}`.
4. A script compared each top-level form of the old file with the form of the same name in the three files. They
   differ only in the `:stratum` number, `defn-` against `defn` for the three made public, and the two calls in item
   5 above.
5. No other file refers to a definition this change moves. The other uses of one of the names are the CLI's own
   `remote-origin-url` and prose in `components/pr-lifecycle`.
6. The workflow component's 201 test namespaces: 1264 tests, 5398 assertions. One test fails,
   `the-announced-path-is-absolute-for-a-relative-root` in `runner-checkpoint-test`. It fails the same way on `main`
   on this host.
7. `bb pre-commit` passes.

## Deployment Plan

No config change. `config/phase/namespaces.edn` still loads `ai.miniforge.workflow.observe-phase`, which requires the
two new namespaces.

## Related Issues/PRs

1. [#3585](https://github.com/miniforge-ai/miniforge/pull/3585) added the work spec.
2. Dogfood run `4bca7708` (2026-12-28) wrote this change from that spec. Its implement phase took 3.0 minutes and
   496,876 tokens, and its gates passed. Its verify phase reported 28 failing tests, in the PR fix loop's push and
   git-environment tests. Those need `git --no-lazy-fetch`, and the host's git 2.43 does not have it. The run was
   ended there, and the change was reviewed and committed by hand.
3. `work/observe-own-prs.spec.edn` is the change this unblocks.

## Checklist

1. [x] No change in behaviour: each definition keeps its name, arguments, docstring and body.
2. [x] The phase entry points and the defaults registration stay in `ai.miniforge.workflow.observe-phase`.
3. [x] No new dependency between components.
4. [x] No assertion changes.
