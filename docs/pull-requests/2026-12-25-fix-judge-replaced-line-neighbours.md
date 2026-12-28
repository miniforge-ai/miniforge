<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a line next to a replaced one is still the base's

**Branch:** `fix/judge-replaced-line-neighbours`
**Base:** `main`

## Overview

The verify policy gate no longer blocks on a judge finding about an
untouched line only because the change replaced the line next to it.

## Motivation

With the default finding scope, `:edited-lines`, a judge finding is a warning
when the code it quotes sits only on lines the change left alone. A line next
to a removal counts as changed, because a removed line leaves no line of its
own in the new version (#3243).

The gate read a replacement as a removal too, so it also counted the lines on
either side of every replaced line. A dogfood run on 2026-12-25 changed the
`let` on line 63 of `tasks/dogfood.clj`. The judge reported the raw string in
the `println` on line 62, which main already had, and the gate blocked. The
run went back to implement, moved that string into the message catalog, which
its spec had told it to leave alone, and ran verify again for 25 minutes.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/git_change.clj` | `hunk-touched-lines` counts the lines on either side of a hunk only when the hunk removes more lines than it adds. A replaced line is touched on the line that replaced it. |
| `gate/policy_pack/scope.clj` | The docstring of `pre-existing?` points to `git-change/touched-lines` for what counts as touched. No code change. |
| `config/governance/policy-judge.edn` | The comment on `:edited-lines` states the rule. The value is unchanged. |
| `config/governance/digests.edn` | The digest of `policy-judge.edn`, which covers its comments. |
| `gate/judge_fixtures.clj` (test) | `check-change`, the gate on one change with a stub judge, moved out of the catalog integration test so two test files can use it. |

### What this lets through

A change that puts another line in the place of one that mattered can make
the next line wrong. For example, `(validate! x)` becomes `(log x)` above an
untouched `(save x)`. A finding that quotes only `(save x)` was blocked and is
now a warning. A finding that quotes the new line still blocks, and so does
any finding next to a hunk that removes more lines than it adds. #3243 already
accepted the same gap for a line added next to untouched code. Setting the
finding scope to `:edited-forms` blocks all of these.

## Testing Plan

1. `git_change_test`: one line replaced by one or by two touches only the new
   lines. Two lines replaced by one touch the lines on either side. The cases
   for an addition, a removal and a removal at the top of the file stay.
2. `policy_pack_replaced_line_integration_test`, new, with a real repository:
   findings on the untouched lines above and below a replaced one warn, a
   finding on the new line blocks, and a finding next to two lines replaced by
   one blocks. It is in `projects/miniforge/test` because each case takes more
   than 100 ms.
3. The gate's scope, catalog, git-change and policy-pack tests pass with these:
   73 tests, 243 assertions, under Babashka. CI runs them on the JVM.
4. Six breakages of the condition were each run against tests 1 and 2, and each
   fails at least one: the rule before this change, counting equal hunks,
   never counting the sides, counting them only when nothing is added, always
   counting them, and the comparison reversed.
5. The dogfood run's own diff of `tasks/dogfood.clj` was read by both versions.
   Line 62 is touched under main's rule and not under this one. Line 63 is
   touched under both.
6. `digest_test` passes with the new digest of `policy-judge.edn` and fails with
   main's.

## Deployment Plan

None. The change applies to the next verify run.

## Related Issues/PRs

1. #3243 added the rule that a finding on code the change left alone warns.
2. #3204 made the finding scope a setting.

## Checklist

- [x] Tests added
- [x] Each breakage of the condition fails a test
- [x] No new user-facing text
