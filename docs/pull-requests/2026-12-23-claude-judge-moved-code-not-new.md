<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a form whose only change is its stratum label is not edited

## Overview

The verify policy gate blocks on a judge finding only inside the forms a change
edits. A form the base holds with the same text is not edited, wherever the
change moves it. A form whose stratum label changed did not match its base
copy, so every judge finding inside it was in scope.

The gate now compares forms with their stratum labels removed from the heads
of the def forms in both the changed file and its base, where stratum-lint
writes them. A form that only gained, lost or renumbered its label matches its
base copy and is not edited, so a finding inside it is a warning. Any other
change to the form keeps it edited. That includes a change to a label written
inside a string, regex literal or comment, which is a value or a remark, and to
metadata outside a def's head, such as on a quoted value, which the code reads.
Both are left as written.

## Motivation

The `:lint` gate runs stratum-lint with `--fix`. When it relayers a file, it
writes `^{:stratum N}` on form headers and moves forms between layers. A judge
finding on such a form's body, code the base already had, then blocked the
task. The implementer could clear it only by rewriting the base's code, which
is out of the task's scope and can change its behaviour.

The rule for judge findings is that a finding counts against a task only when
the task made the code worse than the base. A new label on unchanged code does
not make it worse.

A first approach compared how often the base and the change hold the quoted
code. It would also have let through a finding on a call whose guard the
change removed. The call is re-indented, so git reports it as added, and the
base holds it as often. Matching whole forms after removing only the labels
keeps that case blocking, because removing the guard changes the form's text.

## Changes in Detail

| File | Change |
|------|--------|
| `components/gate/src/ai/miniforge/gate/edited_forms.clj` | `stratum-labels` patterns and `without-stratum-labels`, which removes a label alone (`^{:stratum 1}` and the space after it) and a label first in a map with other keys (`^{:stratum 1 :private true}`). Neither crosses a line, so line numbers stay put. `def-head` matches a def form's opening symbol and the metadata before its name, the one place stratum-lint writes a label (its `def-head-re` and `tag-def-string`), and labels are removed there alone, by `unlabelled-head`. `kept-token?` names the tokens left as written. `source-tokens` splits the source where the reader starts a token: strings and regex literals, line comments, character literals, whitespace, numbers, symbols and keywords, `#` dispatches and single characters. A `#!` then opens a comment where the reader opens one, after a quote, a number or a `#_` too, and never inside a symbol or keyword. Def heads are matched in the code between strings, comments and character literals. A string is matched with possessive runs, because a repeated alternation overflows the regex engine's stack on a long string. |
| `components/gate/src/ai/miniforge/gate/policy_pack/scope.clj` | `file-scope` computes the edited lines from the file and its base with labels removed. The placement text, touched lines and line count still come from the real file. Docstrings updated. |
| `components/gate/test/ai/miniforge/gate/edited_forms_test.clj` | `without-stratum-labels-keeps-every-line-test`. |
| `components/gate/test/ai/miniforge/gate/policy_pack_scope_test.clj` | `a-form-the-change-only-relabelled-is-not-edited-test`. |
| This document. | |

`edited-lines` itself is unchanged, and so is the syntax gate, its other caller.

## Testing Plan

- `a-form-the-change-only-relabelled-is-not-edited-test`:
  - Form `b`, labelled and moved above form `a`, warns on a finding on its body
    or its header.
  - So does a label beside other metadata, renumbered as the form moves.
  - Blocking cases: a labelled and moved form whose body changed, a labelled
    copy added while the original stays, a guard removed from a form as it is
    labelled, a label written inside a string literal that the change
    renumbered, a labelled def head written inside a string after a `#!` or
    `'#!` comment holding a quote, and a renumbered label on a quoted value.
- The three warning cases fail with `scope.clj` from main, and the blocking
  cases pass with it.
- `without-stratum-labels-keeps-every-line-test` checks both label shapes, a
  label first in a map that holds a docstring, a `{:stratum 2}` map that is not
  metadata, a label kept inside a string, a regex literal and a comment, a
  label removed after a `\"` character literal, a quote in a `#!` comment that
  opens no string, also after a quote, a number, `#_` and `#'`, a `#!` inside a
  symbol or keyword that opens no comment, a label kept on a quoted value, a
  20,000-escape string read without a stack overflow, and nil. The `#!`
  boundaries match what Clojure 1.12's reader reads.
- The string-literal blocking case and the strings-and-comments assertion fail
  with this PR's first `edited_forms.clj`, which replaced labels across the
  whole file. The two `#!` quote cases fail with its second, which read `#!`
  as code. The `#!` cases after a quote, a number, `#_` and `#'`, and the
  quoted-value case, fail with its third, which opened a `#!` comment only
  after whitespace or a delimiter and removed labels anywhere in code.
- Over the repository's 5,078 Clojure files, `without-stratum-labels` keeps
  every file's line count and returns the same text as the third version.
- `policy-pack-scope-test`, `edited-forms-test`, `policy-pack.placement-test`
  and `git-change-test` pass: 71 tests, 211 assertions.

## Deployment Plan

No configuration or data migration. The change takes effect for the next verify
run.

## Related Issues/PRs

- Builds on the base-baseline demotion for judge findings and on whole-form
  matching in `edited-forms`.

## Checklist

- [x] Tests added for the new behaviour
- [x] Existing tests unchanged
- [x] Stratum metadata and docstrings on changed functions
