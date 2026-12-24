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

The gate now compares forms with their stratum labels removed in both the
changed file and its base, only where stratum-lint writes them: the head of a
top-level def form in a `.clj` or `.cljc` file. A form that only gained, lost or
renumbered its label matches its base copy and is not edited, so a finding
inside it is a warning. Any other change to the form keeps it edited. That
includes a change to a label anywhere else, which is a value or a remark: in a
string, regex literal or comment, on a quoted value, in a quoted or nested def
form, inside a reader conditional, and in EDN data or any other file. All of
these are left as written.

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
| `components/gate/src/ai/miniforge/gate/edited_forms.clj` | `stratum-labels` patterns and `without-stratum-labels`, which removes a label alone (`^{:stratum 1}` and the space after it) and a label first in a map with other keys (`^{:stratum 1 :private true}`). Neither crosses a line, so line numbers stay put. Labels are removed only at the start of each top-level form, as edamame reads them (`form-spans`), and only in `.clj` and `.cljc` files (`source-extensions`), the files stratum-lint collects and this repo's lint gate passes it. There `unlabelled-at` matches `def-head`, a def form's opening symbol and the metadata before its name, the one place stratum-lint writes a label (its `def-form?`, `def-head-re` and `tag-def-string`), and removes the labels in it. A map in a head ends at a string, comment, character literal or reader dispatch (`#`), and the head ends at metadata that starts with `#`, so a docstring's text is never matched and a label that a `#!` comment or `#_` discard in the head gives to another form is kept. `line-offsets` turns edamame's line and column into an offset, with a carriage return and line feed counted as one line end, as the reader counts them. Content edamame cannot read is returned as it is, and `edited-lines` then reports that it cannot be placed. |
| `components/gate/src/ai/miniforge/gate/policy_pack/scope.clj` | `file-scope` computes the edited lines from the file and its base with labels removed, passing the file's path. The placement text, touched lines and line count still come from the real file. Docstrings updated. |
| `components/gate/test/ai/miniforge/gate/edited_forms_test.clj` | `without-stratum-labels-keeps-every-line-test`. |
| `components/gate/test/ai/miniforge/gate/policy_pack_scope_test.clj` | `a-form-the-change-only-relabelled-is-not-edited-test`. `base-worktree` and `check` take the changed file's path, `path` unless given, so a case can change an EDN file. |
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
    `'#!` comment holding a quote, a renumbered label on a quoted value, a
    renumbered label in a def form quoted with `'` and with `quote` inside a
    def, a renumbered label in a def form in an EDN map entry, and a
    renumbered label that a `#!` comment in a metadata map gives to a vector
    in it, or that a `^#_` discard gives to the tag symbol after it.
- The three warning cases fail with `scope.clj` from main, and the blocking
  cases pass with it.
- `without-stratum-labels-keeps-every-line-test` checks both label shapes, a
  label first in a map that holds a docstring, a `{:stratum 2}` map that is not
  metadata, a label kept inside a string, a regex literal and a comment, a
  label removed after a `\"` character literal, a quote in a `#!` comment that
  opens no string, also after a quote, a number, `#_` and `#'`, a `#!` inside a
  symbol or keyword that opens no comment, a label kept on a quoted value, a
  20,000-escape string, labels removed on lines that end in a carriage return
  and line feed, a label removed first in a map that holds a reader
  conditional, labels kept where a `#!` comment or `#_` discard in the head
  gives them to another form, labels kept in a def form quoted or nested in a
  def, quoted at the top level or inside a reader conditional, content the
  reader cannot read kept as it is, labels kept in an EDN, `.bb` and Markdown
  file, and nil.
- Earlier versions of `edited_forms.clj` in this PR fail these tests:
  - The first replaced labels across the whole file; the string-literal
    blocking case and the strings-and-comments assertion fail with it.
  - The second read `#!` as code; the two `#!` quote cases fail with it.
  - The third opened a `#!` comment only after whitespace or a delimiter; the
    `#!` cases after a quote, a number, `#_` and `#'`, and the quoted-value
    case, fail with it.
  - The fourth removed labels from any def head in code and in every file;
    the quoted and nested def-form cases, the EDN blocking case, the
    other-file cases and the `^#_` cases fail with it.
  - The fifth ended a map in a head at a `;` comment but not at a `#!` one,
    and let metadata start with `#`; the `#!` and `^#_` cases fail with it,
    in both tests.
- Over the branch's 5,069 `.clj` and `.cljc` files, `without-stratum-labels`
  keeps every file's line count and returns the same text as the fourth
  version: no file holds a label outside a top-level def head.
- `policy-pack-scope-test`, `edited-forms-test`, `policy-pack.placement-test`
  and `git-change-test` pass: 71 tests, 237 assertions. With the fourth
  version's code, 13 of the new assertions fail, and with the fifth's, 4;
  the rest pass.

## Deployment Plan

No configuration or data migration. The change takes effect for the next verify
run.

## Related Issues/PRs

- Builds on the base-baseline demotion for judge findings and on whole-form
  matching in `edited-forms`.

## Checklist

- [x] Tests added for the new behaviour
- [x] Existing tests' assertions unchanged
- [x] Stratum metadata and docstrings on changed functions
