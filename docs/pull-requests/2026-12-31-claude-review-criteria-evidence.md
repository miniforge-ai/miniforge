<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent): check the evidence a review cites for each acceptance criterion

## Overview

This adds a pure checker for the evidence a reviewer cites for each spec
acceptance criterion. Nothing calls it yet. A later PR asks the reviewer
for the citations and turns the checker's findings into blocking issues.

Each citation names one criterion and says what shows it met:

- `:behavior`, the default: a quote from a non-test file that uses the new
  code, with the name it uses.
- `:code`: a `deftest` in a test file.
- `:file`: a file the change touched, such as a doc or a prompt.

Every citation must name a file the change touched; the checker reads only
those. It reads a Clojure file as forms with edamame, so comments, strings,
`#_` forms and rich comment blocks never count as code. A quoted form is
data, where only a keyword counts. A syntax-quote's template is code, so a
macro's call to the name counts.

A `:behavior` quote must match live code that uses the cited name. A
binding of the name is no use, and a local of the name hides it within its
scope. A definition of an unqualified name holds no use of it. The `ns`
form and a `declare` do not count, and a test file never counts as a
caller. A `:code` citation must name a live `deftest`. A criterion with no
citation that holds gets a finding.

## Motivation

In several dogfood runs, the run-level review called spec criteria met that
were not. In some, only tests called the new code, so the system never ran
it. The reviewer prompt already asks for a non-test caller, but nothing
checks the answer. This checker covers that case.

Asking for a citation per criterion makes the claim checkable. This PR is
the checker; the next PR asks for the citations and wires the check in.

No citation may name a file the change left alone. Such a file cannot call
code the change adds. A change can also alter code that already had
callers. A test in the change then shows the new behavior, while a caller
that predates the change shows nothing new.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/src/ai/miniforge/agent/reviewer/criteria_evidence.clj` | New. `findings` returns one finding for each criterion no citation shows met |
| `components/agent/src/ai/miniforge/agent/reviewer/source_forms.clj` | New. Reads Clojure source as forms: the live `deftest` names, and where live code uses a symbol or keyword |
| `components/agent/src/ai/miniforge/agent/reviewer/source_scope.clj` | New. How a form that binds locals reads: which parts are bindings and which are code, and where a local hides a cited name |
| `components/agent/src/ai/miniforge/agent/reviewer/source_text.clj` | New. The stretches of a file a quote matches, and whether a reader's position falls inside one |
| `components/agent/deps.edn` | Adds `borkdude/edamame` 1.6.42, the version the gate component already uses |
| `components/agent/src/ai/miniforge/agent/scope_paths.clj` | Gains `test-path?`, moved from the curator unchanged, so the reviewer and the curator share one definition of a test path |
| `components/agent/src/ai/miniforge/agent/curator/evidence.clj` | `detect-tests-added` calls `paths/test-path?`. Stratum-lint moved it to layer 0 |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test.clj` | New. Each problem a citation can have, including quotes of a comment, a definition or a rich comment block |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test_support.clj` | New. The change the tests check citations against |
| `components/agent/test/ai/miniforge/agent/reviewer/source_forms_test.clj` | New. Live code only, type hints, longer and dotted names, aliases, keywords, quotes, bindings and locals |
| `components/agent/test/ai/miniforge/agent/reviewer/source_text_test.clj` | New. Quote stretches, positions and whole words |
| `docs/pull-requests/2026-12-31-claude-review-criteria-evidence.md` | This doc |

A quote may leave out closing parens, and may elide a stretch with `...` or
`…`. Any run of whitespace in it matches any other. The checker finds each
stretch of the file the quote matches. It then requires a live use of the
name, as the reader places it, to lie wholly inside one of them. The reader
sees `(run-checks ctx)`, `(run+checks ctx)` and `(run/checks ctx)` as other
symbols, so none of them uses `run`.

## What this leaves out

A file that is not Clojure, such as a Python script, is matched as text.
There the name need only be a whole word of the quote, so the checker
cannot tell a call from a definition or a comment.

Some forms read less exactly than Clojure does. A `case` constant counts as
a use. An `if-let` local hides the name in the else branch too, and so does
a name in a destructuring default. A call whose head starts with `def` and
whose second element is the cited name reads as its definition.

It also does not catch new code whose only caller is itself called only by
tests. Nor does it catch tests that stub a call so that the property under
test never runs.

## Testing

- The new tests and `ai.miniforge.agent.curator-test` pass. The new tests
  are `source-forms-test`, `source-text-test` and `criteria-evidence-test`,
  all under `ai.miniforge.agent.reviewer`.
- The text-based checker this replaces accepted citations these tests now
  reject: a comment's copy of a call, a type-hinted definition and a
  commented-out `deftest`. It also matched the quote `(run)` against
  `(run/checks ctx)`, and took `run+checks` and `run.checks` as uses of
  `run`.
- clj-kondo, cljfmt and stratum-lint report nothing on the changed files.
