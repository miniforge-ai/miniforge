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

- `:behavior`, the default: a line of a non-test file that uses the new
  code, with the name it uses.
- `:code`: a `deftest` in a test file.
- `:file`: a file the change touched, such as a doc or a prompt.

The checker reads only the files the change touched. A quote from a changed
file must be in the file and use the name whole. It must not be the name's
own definition or a comment. A test file never counts as a `:behavior`
caller. A file the change left alone is not read, so a caller cited there
stands. The one exception is a name the change defines anew, since no
unchanged file can call it. A criterion with no citation that holds gets a
finding.

## Motivation

In several dogfood runs, the run-level review called spec criteria met that
were not. In some, only tests called the new code, so the system never ran
it. The reviewer prompt already asks for a non-test caller, but nothing
checks the answer. This checker covers that case.

Asking for a citation per criterion makes the claim checkable. This PR is
the checker; the next PR asks for the citations and wires the check in.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/src/ai/miniforge/agent/reviewer/criteria_evidence.clj` | New. `findings` returns one finding for each criterion no citation shows met. `defined-names` lists the names a change adds: what a created file or an added line binds, less what a removed line binds |
| `components/agent/src/ai/miniforge/agent/reviewer/source_text.clj` | New. Reads Clojure source as text: the names definition forms bind, whether a line uses a name whole, and whether a file holds a quoted line |
| `components/agent/src/ai/miniforge/agent/scope_paths.clj` | Gains `test-path?`, moved from the curator unchanged, so the reviewer and the curator share one definition of a test path |
| `components/agent/src/ai/miniforge/agent/curator/evidence.clj` | `detect-tests-added` calls `paths/test-path?`. Stratum-lint moved it to layer 0 |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test.clj` | New. Each problem a citation can have, a moved definition, and a criterion cited twice |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test_support.clj` | New. The change the tests check citations against |
| `components/agent/test/ai/miniforge/agent/reviewer/source_text_test.clj` | New. Whole-name use, alias and keyword names, and quotes that elide or stop inside a symbol |
| `docs/pull-requests/2026-12-31-claude-review-criteria-evidence.md` | This doc |

A quote may leave out closing parens, and may elide a stretch with `...` or
`…`. Each part it keeps must appear in order, and none may start or end
inside a symbol. So the quote `(run)` does not match `(run-checks ctx)`.

## What this leaves out

The checker trusts a caller cited in an unchanged file when the name it
uses already existed. Reading those files would need the capsule in
governed mode, and a quote there could only confirm a call the base
already had.

It also does not catch new code whose only caller is itself called only by
tests. Nor does it catch tests that stub a call so that the property under
test never runs.

## Testing

- `ai.miniforge.agent.reviewer.criteria-evidence-test`,
  `ai.miniforge.agent.reviewer.source-text-test` and
  `ai.miniforge.agent.curator-test` pass: 27 tests, 101 assertions.
- With the test-caller or unchanged-caller check removed, or with `:` left
  out of the name boundary, the new tests fail.
- clj-kondo, cljfmt and stratum-lint report nothing on the changed files.
