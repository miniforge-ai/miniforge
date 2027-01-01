<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent): evidence checker reads the files a change left alone

## Overview

The evidence checker from #3788 refused every citation of a file the
change left alone. `criteria-evidence/findings` now takes a fourth map: the
repository's text of each cited file the change left alone. A citation in
such a file can then show a criterion met before the change, by
`:behavior` or `:code`.

Nothing calls the checker yet. #3801 calls it from the reviewer and reads
the left-alone files from the run's worktree. This PR moves the checker's
part of #3801 out, so each PR stays under the 600-line budget.

## Motivation

A spec can be partly done already: the logging works, and only its docs
need changing. Under #3788 no citation could show the logging criterion
met, because the change did not touch the file that logs. The reviewer
could only call such a criterion unmet, and the gate would block a sound
change.

Copilot's review of #3801 also found that a method inside a reader
conditional got past the checker's guard. This PR fixes that too.
Copilot's review of this PR found three more ways past the guard. One
is a nested reader conditional. Another is a `defstruct` or `definline`
inside another form, and the third a definition in a file not read as
Clojure.

## How it works

- **Files the change left alone.** An entry's `:file` is looked up in the
  change first, then in the left-alone map. A file in neither gives
  `:evidence/file-not-found`, which replaces `:evidence/file-not-in-change`.
- **Changed definitions.** A `:behavior` citation in a left-alone file may
  not name a var or method a changed file defines. The criterion is then
  about the change's version of that var, so its evidence has to be in the
  change, such as a test. Such a citation gives
  `:evidence/changed-definition`.
- **What counts as defined.** A top-level definition counts, and so does
  one inside a `do`, a reader conditional's branch, or another
  definition's initializer. Each method a protocol, type, `reify`, `proxy`
  or `extend-type` form names counts, including one a reader conditional
  holds. Inside any form but a `do`, only a core head such as `defn`,
  `defstruct` or `definline` defines a name, so `(default-opts x)`
  defines nothing. A var defined
  only in a `comment` block, bare or qualified, does not count.
- **Files not read as Clojure.** A changed file the checker does not read
  as Clojure forms counts as defining each whole word it holds. That covers
  a Python script and a Clojure file that does not parse. So when a changed
  `core.py` holds `run_checks`, a left-alone `app.py` may not cite it.
- **Keywords.** A keyword is not a var, so a keyword citation skips the
  changed-definition check.
- **`:file` citations.** A `:file` citation must name a file the change
  added or edited. A file the change left alone, or one it deleted, which
  has no content in the change, gives `:evidence/not-edited`.
- **Methods in a reader conditional.** `defined-methods` reads the methods
  each branch of a reader conditional holds, spliced, nested or not. Before, a
  walk of an `extend-type` read such a conditional as plain code. So
  `(extend-type T P #?(:clj (stop [x] x)))` counted as a call of `stop`,
  and the checker missed `stop` as a method the change defines.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/src/ai/miniforge/agent/reviewer/criteria_evidence.clj` | `findings` takes the left-alone map. New `definitions` and `defined-in` collect the names the changed files define, and treat each word of a changed file not read as Clojure as defined. `entry-problem` reads a cited file from either map, refuses a left-alone use of a changed definition, and refuses a `:file` citation of a file the change did not add or edit |
| `components/agent/src/ai/miniforge/agent/reviewer/source_forms.clj` | New `definition-heads`, the core heads that define a name inside another form, and `defined-methods`, the methods a type, protocol or `extend-type` form names. `branches` returns a form that is not a reader conditional as its own branch, and reads a nested conditional's branches, so `defined-methods` and the type walk read a conditional's methods. `read-forms` uses `branches` in place of `top-level`, which did the same work |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test.clj` | A use in a left-alone file holds, unless it names a var or method a changed file defines: at top level, in a reader conditional inside a `do`, in a definition's initializer, or in an `extend-type`, directly or in a reader conditional, nested or spliced. So does a `defstruct` or `definline` in an initializer, and any word of a changed script or a changed Clojure file that does not parse. A keyword use holds. A `:file` citation of a left-alone or deleted file does not, and a file in neither map is not found |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test_support.clj` | The changed file gains the definitions those tests cite, and the change gains a deleted file. Two left-alone files, one Clojure and one Python |
| `components/agent/test/ai/miniforge/agent/reviewer/source_forms_test.clj` | A method a reader conditional holds, spliced, nested or not, is no call of its name |
| `docs/pull-requests/2027-01-01-claude-evidence-checker-left-alone.md` | This doc |

## What this leaves out

The checker matches names, not resolved vars. A var or method of the same
name in another namespace counts as the changed one. Such a citation is
then refused even when it is sound. A keyword the change adds, cited from
a left-alone file, is not caught. A record's constructors, `->Foo` and
`map->Foo`, are not read as names the record defines. Inside any form but
a `do`, only a core definition head defines a name, so a project's own def
macro there is missed. A changed file not read as Clojure refuses a
left-alone citation of any word it holds, even one it only mentions, as a
doc does.

The checker reads a file by its content, not its action. So it treats a
file the change emptied, or added empty, as deleted.

## Testing

- The checker, source-forms and source-text tests pass: 14 tests with 98
  assertions and 0 failures. They are `criteria-evidence-test`,
  `source-forms-test` and `source-text-test`, under
  `ai.miniforge.agent.reviewer`.
- With `source_forms.clj` as #3801 has it, without the reader-conditional
  fix, 3 assertions fail. A method in a reader conditional, plain or
  spliced, reads as a call of its name. A left-alone use of `halt` or
  `pause`, methods a changed `extend-type` defines in a reader
  conditional, is not refused.
- With the checker as 61bd00263f has it, the tests for Copilot's review of
  this PR fail 7 assertions. A method in a nested reader conditional reads
  as a call of its name, and a left-alone use of it is not refused. Nor is
  a left-alone use of a `defstruct` or `definline` name from an
  initializer. Nor is one of a word in a changed Python script, or in a
  changed Clojure file that does not parse.
- clj-kondo, cljfmt and stratum-lint report nothing on the changed files.
  `bb commit-budget`: 55 of 200 lines for this commit.
