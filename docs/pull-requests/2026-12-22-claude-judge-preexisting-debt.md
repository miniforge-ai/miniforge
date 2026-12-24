<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): judge findings on code the change left as the base had it do not block

## Overview

The verify policy gate's LLM judge sees each changed file whole. Since the
change-scope work, only findings inside the top-level forms the change edits
block; findings elsewhere in the file are warnings. This PR adds a second
demotion inside edited forms: a finding becomes a non-blocking warning when
the code it quotes, everywhere the file holds it, sits on lines the change
leaves alone, with nothing removed beside them. The base already had that
code there, so the change did not make it worse.

A finding keeps blocking when:

- any place its quote is held touches a line the change adds, or sits next to
  lines the change removes;
- its cited line is not inside a place that holds its quote, so the citation
  and the quote disagree;
- it has no quote, or the file does not hold its quote;
- its file is new, since every line of a new file is added.

## Motivation

In a dogfood run, a task added three tests to an existing test file. The
judge sees the whole file, and the new tests sat inside an edited form. The
judge denied the task twice for code in that form that main already had, and
the task ran out of redirects fixing debt it had not written. The operator's
call: a gate finding counts against a task only when the task made it worse
than main. This PR applies that to the policy judge. The reviewer and the
lint gate have the same problem and get separate PRs.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/git_change.clj` | `touched-lines`: from a zero-context diff, the new version's added lines, plus the lines on either side of every removal. The hunk header pattern is a named constant (`hunk-header`); each hunk is read by `hunk-touched-lines`. |
| `gate/policy_pack/placement.clj` | `quote-spans`: every run of consecutive lines that holds a finding's whole quote, each quote line trimmed and a trailing elision dropped (`quote-lines`). `span-covers?` tests a span against a set of line numbers. |
| `gate/policy_pack/scope.clj` | `file-scope` records `:touched`; `pre-existing?` tests a finding; `scope-entry` demotes pre-existing findings after the outside-change demotion. Docstrings updated. |
| `gate/policy_pack/demotion.clj` | `acting-judge-entry?` is public, so `scope-entry` skips entries already at `:warn` without a copy of the check. |
| `gate/policy_pack.clj` | Namespace docstring states the new rule. |
| `gate/messages/en-US.edn` | `:policy-pack/pre-existing` warning message. |

Matching a quote everywhere, not only at its cited line, catches a change
that adds a copy of existing code: the copy's lines are added, so the finding
blocks.

A removal leaves no line in the new version, so the lines on either side of
it count as touched. A quote that spans the gap a removal left, or sits beside
it, is new in the head even though each of its lines is old.

Demoted findings stay in the gate result as warnings, as outside-change and
`:minor` findings do, and are recorded on the verify phase result. The new
warning message says why the finding did not block: the code was already in
the base, on lines the change leaves alone.

Git reports a removal with an empty new range, `+c,0`, where `c` is the line
before the removed lines (`+0,0` at the top of the file). This was checked
against `git diff --no-index -U0` output.

### Known limitation

A change can make untouched code wrong without touching it. For example, an
edit can leave an untouched binding unused, or a new call can race with an
untouched one. A judge finding that quotes only that untouched code is now a
warning. Removals next to the quote still block. Kondo catches some of these
cases, such as unused bindings, in the lint gate.

## Testing Plan

- `git_change_test`: `touched-lines` covers an addition, a removal, a
  replacement, a removal at the top of the file, and an empty diff.
- `placement_test`: `quote-spans` finds a one-line quote held twice, a
  multi-line quote, a trimmed quote with a trailing ellipsis, and nothing for
  a quote held out of order, an absent quote, no quote, or a blank quote.
  `span-covers?` covers a line inside a span, a one-line span, lines on either
  side, and a nil line.
- `policy_pack_scope_test`: inside an edited form, a finding quoting an
  untouched line warns with the new message. A finding blocks when it quotes:
  - the added line;
  - lines running onto the added line;
  - a line the change added a copy of;
  - the line beside a removal;
  - nothing the file holds;
  - untouched code far from its cited line.
  A finding with no quote also blocks. The existing scope tests still pass,
  including new-file, duplicate-content and unplaceable cases.
- All 30 gate test namespaces: 350 tests, 1417 assertions, 0 failures.
- Each new guard was broken once to check that a test fails: dropping the
  removal sides fails the "beside a removal" case, and dropping the cited-line
  check fails the "far from its cited line" case.

## Deployment Plan

None. The change applies to the next verify run.

## Related Issues/PRs

- Follows the change-scope and judge-grading work in `policy-pack.scope` and
  `policy-pack.demotion`.
- Follow-ups: the reviewer prompt, and an SL003 and kondo ratchet in the lint
  gate, for the same rule.

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] Stratum labels pass `bb lint:stratum-files`
- [x] clj-kondo clean on changed files
- [x] Gate brick tests pass
- [x] Message catalog entry for the new warning
