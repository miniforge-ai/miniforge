<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor: split the planner agent into namespaces of at most three strata

## Overview

`components/agent/src/ai/miniforge/agent/planner.clj` (894 lines) is split
into itself plus four new namespaces under `planner/`. Each has at most three
strata. The code is moved, not rewritten. Behavior is unchanged. Eleven
private defs become public because their callers now sit in another
namespace.

## Motivation

`planner.clj` declared strata 0 to 4. The pre-commit `stratum-lint --fix`
recomputes every def's stratum as its strict depth in the same-file
reference graph, which puts `create-planner` at layer 5. Any staged edit
therefore leaves the file at six layers, and the gate (rule 210, SL003, at
most three) refuses the commit.

The change waiting on this is #2746. A planner call that ends before the
provider reports usage gets `:usage-unavailable? true` from
`result-boundary`. The planner builds its tokens with
`(get llm-response :tokens 0)` and never reads the mark, so it reports 0
tokens. That fix edits `create-planner`, so it is a follow-up PR.

## Changes in Detail

1. Namespaces, under `components/agent/src/ai/miniforge/agent/`:

   | Namespace | Holds | Strata |
   |---|---|---|
   | `planner` | `create-planner`, the system prompt, `spec->text`, the prompt-size event, the call log data and the anomaly helpers | 2 |
   | `planner.plan` | the plan schemas, reading a plan from the LLM response, validation, repair, the already-satisfied check, the summary and task ordering | 3 |
   | `planner.prompt` | the prompt data, the existing-files list (inlined, manifest, or shed), the user prompt and the submission-retry prompt | 3 |
   | `planner.budget` | fitting the user prompt into the context window, shedding file bodies when needed | 2 |
   | `planner.session` | the native-tool disallow list, the main LLM turn, the submission-only retry and reading the plan from either | 3 |

   The namespaces depend in one direction: `budget` uses `prompt`;
   `session` uses `plan` and `prompt`; `planner` uses all four.
2. Made public because a caller is now in another namespace:
   1. In `planner.prompt`: `planner-prompt-data`, `build-user-prompt`,
      `format-existing-files-shed`, `submission-retry-prompt` and
      `create-planner-progress-monitor`.
   2. In `planner.budget`: `assemble-within-budget`.
   3. In `planner.session`: `invoke-planner-session`,
      `recover-submitted-plan`, `normalize-planner-result`,
      `parsed-plan-or-anomaly` and `planner-submission-retry?`.
3. One docstring edit. `parsed-plan-or-anomaly` said it was private and that
   tests reach it through the var. It is now public, so that sentence is
   dropped.
4. Comments. Three section labels are dropped, because the sections they
   named no longer exist: ";; Planner-specific schemas", ";; Public API" and
   ";; Planner functions". The note above `repair-plan` moved with it. It
   named a function removed long ago; it now states only why there is no
   fallback plan, and points at `create-planner`'s invoke-fn.
5. Callers point at the new namespaces, with no re-export shims:
   `interface/specialized.clj` (the schemas, summary, task order and
   validation), `planner_test.clj`, `parser_validation_test.clj`,
   `anomaly/planner_helpers_test.clj` and `tool_policy_test.clj`. The
   autofix also tagged the deftests in `planner_helpers_test.clj`, which had
   no stratum metadata.
6. The rich comment block's validation and task-order examples moved to
   `planner.plan`.
7. Two `work/` specs named `planner/validate-plan`,
   `planner/planner-disallowed-tools` and `planner/parsed-plan-or-anomaly`.
   They now name the new namespaces, so an agent reading them finds the
   right file.

The split is one commit; a second commit rewrites the note and the spec
references. A rule 210 split cannot be sliced into smaller commits. The gate
fails any staged `planner.clj` above three layers. The file drops to two
only when the prompt, budget, plan and session groups have all left. The
commit therefore uses `MINIFORGE_COMMIT_BUDGET_OVERRIDE` (1077 reportable
lines; each moved line counts once deleted and once added). The PR body
carries the `MINIFORGE_PR_BUDGET_OVERRIDE:` line. The stratum gate runs in
its default blocking mode and passes.

## Testing Plan

1. Behavior-neutral check. Every top-level def of `main`'s `planner.clj` was
   compared with every one in the five files. Stratum metadata and
   `^:private` were stripped, `defn-` was read as `defn`, and the four new
   aliases were normalized away. Result: 37 defs before, 37 after, none
   added or removed. 36 are identical; the 37th is the docstring edit in
   item 3.
2. stratum-lint passes on every changed file.
3. clj-kondo: no warnings on the changed files.
4. Tests: no test changes beyond pointing four test files at the new
   aliases, since this PR only moves code. Their 73 top-level forms match
   `main`'s once the aliases are normalized.
5. The agent component suite passes, run with `phase-software-factory`'s
   plan-phase tests: 648 tests, 3142 assertions.

## Deployment Plan

None. `ai.miniforge.agent.planner/create-planner` keeps its name and
signature. The agent interface re-exports the same vars as before.

## Known gaps

Pre-existing in the moved code, left as-is to keep this PR a move:

1. Raw English prose in `validate-plan`, `validate-already-satisfied` and
   `parsed-plan-or-anomaly`, which rule 050 would route through the message
   catalog.
2. `repair-plan` threads its result through an atom and a series of `swap!`
   calls where a `cond->` pipeline would do.
3. `emit-prompt-size!` uses a bare `try`/`catch Exception`.

## Related Issues/PRs

Step 2 of 3 for #2746. Step 1 splits `tester.clj` the same way. Step 3
carries `:usage-unavailable?` into both roles' metrics.

## Checklist

- [x] Five namespaces, each at most 3 strata
- [x] Callers updated, no shims
- [x] Behavior-neutral check
- [x] Tests pass
