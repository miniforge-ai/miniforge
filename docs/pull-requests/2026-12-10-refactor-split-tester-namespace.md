<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor: split the tester agent into namespaces of at most three strata

## Overview

`components/agent/src/ai/miniforge/agent/tester.clj` (485 lines) is split
into itself plus two new namespaces under `tester/`. Each has at most three
strata. The code is moved, not rewritten. Behavior is unchanged. Three
private defs become public because their callers now sit in another
namespace.

## Motivation

`tester.clj` declared no `^{:stratum n}` metadata. The first staged edit to
it makes the pre-commit `stratum-lint --fix` assign every def its strict
depth. That puts `create-tester` at layer 3, so the file has four layers,
and the gate (rule 210, SL003, at most three) refuses the commit.

The change waiting on this is #2746. A tester call that ends before the
provider reports usage gets `:usage-unavailable? true` from
`result-boundary`, but the tester's success metrics drop that mark and
report 0 tokens. That fix edits `create-tester`, so it is a follow-up PR.

## Changes in Detail

1. Namespaces, under `components/agent/src/ai/miniforge/agent/`:

   | Namespace | Holds | Strata |
   |---|---|---|
   | `tester` | `create-tester`, the tester session call, the prompts, `code->text`, `repair-test-artifact` and the native-tool disallow list | 3 |
   | `tester.artifact` | the test artifact schemas, validation, enrichment, assertion and case counts, the success metrics and the summaries | 3 |
   | `tester.response` | reading the LLM response: an EDN artifact, or test files from markdown code blocks | 3 |

2. Made public because a caller is now in another namespace:
   `tester.artifact/test-artifact-metrics`,
   `tester.artifact/enrich-test-artifact` and
   `tester.response/code-block-test-artifact`.
3. Callers point at the new namespaces, with no re-export shims:
   `interface/specialized.clj` (the schemas, summaries, coverage check and
   validation) and `tester_test.clj`.
4. Stratum metadata. The autofix tagged every def in `tester.clj` and in
   `tester_test.clj`, and regrouped the test file's deftests under layer
   headings. `tester_test.clj` had layer headings but no metadata, so this
   regrouping accounts for most of its diff.
5. The rich comment block's validation and coverage examples moved to
   `tester.artifact`, next to the functions they call.
   `tester.response` gained a one-line parse example.
6. Comments in `tester.clj`. The autofix attached two section banners,
   `;; Tester functions` and `;; Public API`, to the forms below them. The
   second then sat on a private function, so both are removed. A note
   that named a function removed long ago now states only its reason.

The split is one commit; a second commit edits only those comments. A rule 210 split cannot be sliced into smaller
commits. The gate
fails any staged `tester.clj` still at four layers. The file drops to three
only when all three layer-2 dependencies of `create-tester` leave together.
The commit therefore uses `MINIFORGE_COMMIT_BUDGET_OVERRIDE` (654 reportable
lines), and the PR body carries the `MINIFORGE_PR_BUDGET_OVERRIDE:` line. The
stratum gate runs in its default blocking mode and passes.

## Testing Plan

1. Behavior-neutral check. Every top-level def of `main`'s `tester.clj` was
   compared with every one in the three files. Stratum metadata and
   `^:private` were stripped, `defn-` was read as `defn`, and the two new
   aliases were normalized away. Result: 27 defs before, 27 after, all 27
   identical, none added or removed.
2. stratum-lint passes on every changed file.
3. clj-kondo: no warnings on the changed files.
4. Tests: no test changes beyond pointing `tester_test.clj` at the new
   aliases, since this PR only moves code. Its 14 top-level forms match
   `main`'s after the aliases are normalized; only their order changed.
5. The agent component's suite passes (659 tests, 3178 assertions). Code
   outside the component reaches the tester only through
   `agent/create-tester`, whose name and signature are unchanged.

## Deployment Plan

None. `ai.miniforge.agent.tester/create-tester` keeps its name and
signature. The agent interface re-exports the same vars as before.

## Known gaps

Pre-existing in the moved code, left as-is to keep this PR a move:

1. Raw English prose in `validate-test-artifact` and
   `code-block-test-artifact`, which rule 050 would route through the
   message catalog.
2. `repair-test-artifact` threads its result through an atom and a series
   of `swap!` calls where a `cond->` pipeline would do.

## Related Issues/PRs

Step 1 of 3 for #2746. Next: the same split for `planner.clj`, then the fix
that carries `:usage-unavailable?` into both roles' metrics.

## Checklist

- [x] Three namespaces, each at most 3 strata
- [x] Callers updated, no shims
- [x] Behavior-neutral check
- [x] Tests pass
