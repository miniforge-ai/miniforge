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
Copilot's first review of this PR found three more ways past the guard. One
is a nested reader conditional. Another is a `defstruct` or `definline`
inside another form, and the third a definition in a file not read as
Clojure. Its second review found four more, all from reader conditionals
or other languages' names:

- a definition whose name is a reader conditional, as
  `(defn #?(:clj run :cljs go) ...)`;
- a method whose parameter vector is a reader conditional;
- a spliced conditional nested in another, which made the checker throw;
- a Python citation of a qualified name, `core.run_checks`, when a changed
  file defines `run_checks`.

Its third review found that `::a/k` read through the first platform's
`ns` aliases on every platform. So where `a` names `server.api` on `:clj`
and `browser.api` on `:cljs`, a `:cljs` `::a/k` read as `:server.api/k`.

Each fix for a reader-conditional shape had found the next shape it
missed. So the checker no longer reads reader conditionals shape by shape.
It reads each Clojure file once for each platform its conditionals name,
as that platform's reader would.

Copilot's fourth review noted that a C++ global name, `::run`, and a fully
qualified ClojureScript name, `a.core.run`, got past the guard. A record's
constructor, `Job.`, did too. The guard matched a changed Clojure
definition by the whole cited name. It also took any name with a leading
`:` for a keyword, whatever the file.

Its fifth review noted that a protocol method installed with `extend` got
past the guard. There the methods are the keys of a map, and the checker
read only the method forms of an `extend-type`. The review also asked
about removed definitions and about reader conditionals inside a quote.
Neither gets past the guard. A definition the change removes is not a
name it adds, and a left-alone call of a removed name fails the load
gate. A quoted reader conditional reads as data on each platform, so a
quoted `defn` defines nothing and a quoted call is not a use.

Its sixth review noted forms whose head is qualified with `cljs.core`.
The checker took a core head only bare or qualified with `clojure.core`.
So a method a changed `cljs.core/extend-type` defined got past the guard,
and a var defined only in a `cljs.core/comment` block counted as defined.

Its seventh review asked how `#_` works with reader conditionals. On a
platform where a conditional gives nothing, Clojure's reader reads no form
for it. So a `#_` before it discards the form after it. The checker
dropped the conditional instead. In `(defn go [x] #_#?@(:clj []) (run x))`
a quote of the call counted as a use, though no platform reads it. A
`defn` after such a discard counted as a definition.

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
  holds. So does each keyword key of an `extend` call's method
  maps. Inside any form but a `do`, only a core head such as `defn`,
  `defstruct` or `definline` defines a name, so `(default-opts x)`
  defines nothing. A var defined
  only in a `comment` block, bare or qualified, does not count. A core
  head may be bare or qualified with `clojure.core` or `cljs.core`.
- **Files not read as Clojure.** A changed file the checker does not read
  as Clojure forms counts as defining each whole word it holds. That covers
  a Python script and a Clojure file that does not parse. So when a changed
  `core.py` holds `run_checks`, a left-alone `app.py` may not cite it.
- **Qualified names.** A name qualified with `.` or `::`, as
  `core.run_checks`, `::run` or `a.core.run`, counts by its last part. So
  does a record's constructor, `Job.`. That holds for names a changed
  Clojure file defines and for words a changed file not read as Clojure
  holds.
- **Keywords.** A keyword is not a var, so a keyword citation in a Clojure
  file skips the changed-definition check. Outside Clojure a leading `:`
  marks no keyword, so a C++ `::run` is checked.
- **`:file` citations.** A `:file` citation must name a file the change
  added or edited. A file the change left alone, or one it deleted, which
  has no content in the change, gives `:evidence/not-edited`.
- **Reader conditionals.** `read-forms` reads a file once for each
  platform its reader conditionals name, one platform's forms after the
  other's. A platform takes its own branch, else the `:default` one, else
  nothing, and a spliced branch gives the forms it holds. After that no
  step sees a reader conditional. So a name, a parameter vector or a method
  a conditional holds is where that platform's reader puts it. Before, a
  walk of an `extend-type` read such a conditional as plain code. So
  `(extend-type T P #?(:clj (stop [x] x)))` counted as a call of `stop`,
  and the checker missed `stop` as a method the change defines.
- **Bindings per platform.** A local bound on one platform only no longer
  hides a use on another. Before, a parameter `#?(:clj run :cljs x)` hid
  every use of `run`. Now it hides the use on the `:clj` read only, and
  the `:cljs` read shows it. `uses` lists each place once, though a form
  outside any conditional is read once per platform.
- **Discards per platform.** `read-forms` keeps each `#_` as a mark that
  holds the discarded form and the next one. A platform's read drops the
  next form it reads after each mark. Where the discarded form is a
  conditional that gives nothing on that platform, that is the form after
  it, as Clojure's reader does.
- **Aliases per platform.** Each platform's read resolves `::k` and `::a/k`
  through the `ns` form as that platform reads it. So an alias a reader
  conditional gives resolves to that platform's namespace.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/src/ai/miniforge/agent/reviewer/criteria_evidence.clj` | `findings` takes the left-alone map. New `definitions` and `defined-in` collect the names the changed files define, and treat each word of a changed file not read as Clojure as defined. A qualified name or a constructor counts by its last part. `entry-problem` reads a cited file from either map, refuses a left-alone use of a changed definition, skips only a Clojure file's keywords, and refuses a `:file` citation of a file the change did not add or edit. A rich comment block's head is read through `core-form?` |
| `components/agent/src/ai/miniforge/agent/reviewer/source_platforms.clj` | New. `platforms` gives the platforms the reader conditionals in a file name, and `platform-read` gives forms read with their reader conditionals kept as one platform reads them. `discarded` marks a `#_`, and a platform's read drops the next form it reads after the mark |
| `components/agent/src/ai/miniforge/agent/reviewer/source_forms.clj` | New `definition-heads`, the core heads that define a name inside another form, and `defined-methods`, the methods a type, protocol or `extend-type` form names and the keys of an `extend` call's method maps. `read-forms` keeps each `#_` as `discarded` marks it and reads each platform through `platform-read`, with `::` aliases from that platform's `ns` form, in place of `top-level`, which gave a top-level conditional's branches. The walk's reader-conditional clause goes, and `uses` lists each place once. `core-form?` becomes public and takes a head qualified with `cljs.core` too |
| `components/agent/src/ai/miniforge/agent/reviewer/source_bindings.clj` | `binds?` loses its reader-conditional clause, which no read form holds now |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test.clj` | A use in a left-alone file holds, unless it names a var or method a changed file defines: at top level, in a reader conditional inside a `do`, in a definition's initializer, or in an `extend-type`, directly or in a reader conditional, nested or spliced, or named or given parameters by one, or in an `extend`'s method map, or in a form whose head is qualified with `cljs.core`, or by a dotted name or a record's constructor. So does a `defstruct` or `definline` in an initializer, and any word of a changed script or a changed Clojure file that does not parse, cited whole or as a qualified name's last part, a C++ `::` name too. A keyword use holds, and so does a use of a var defined only in a `cljs.core/comment` block or a `defn` every platform discards. A call every platform discards is no use. A `:file` citation of a left-alone or deleted file does not, and a file in neither map is not found |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test_support.clj` | The changed file gains the definitions those tests cite, a record, an `extend`, a `cljs.core` form and a discarded `defn` and call among them, and the change gains a deleted file. Three left-alone files: Clojure, Python and C++ |
| `components/agent/test/ai/miniforge/agent/reviewer/source_forms_test.clj` | A file reads once per platform, taking `:default` where a platform has no branch. A method a reader conditional holds, or whose parameters one gives, is no call of its name. A conditional binds and names per platform, a use outside any conditional is one place, and `::a/k` resolves through the alias that platform's `ns` form gives. A use inside a `cljs.core/comment` block, or hidden by a `cljs.core/let` local, is none. A `#_` before a conditional a platform reads as nothing drops the form after it on that platform, once for each `#_` |
| `docs/pull-requests/2027-01-01-claude-evidence-checker-left-alone.md` | This doc |

## What this leaves out

The checker matches names, not resolved vars. A var or method of the same
name in another namespace counts as the changed one. Such a citation is
then refused even when it is sound. A keyword the change adds, cited from
a left-alone file, is not caught. A record's constructors, `->Foo` and
`map->Foo`, are not read as names the record defines. Inside any form but
a `do`, only a core definition head defines a name, so a project's own def
macro there is missed. An `extend` method map given by a var or a call,
not a map literal, is not read. A changed file not read as Clojure refuses a
left-alone citation of any word it holds, even one it only mentions, as a
doc does.

The checker reads a file by its content, not its action. So it treats a
file the change emptied, or added empty, as deleted.

The per-platform read covers only the platforms a file's conditionals
name. A file with only `#?(:clj ...)` is never read as another platform
would read it, where the conditional gives nothing. Each platform takes
only its own feature or `:default`, so a Babashka read does not fall back
to a `:clj` branch as Babashka does. A map whose key a platform's read
drops pairs the rest of its forms wrongly on that read.

clj-kondo's analysis could replace this reader, since it already reads
reader conditionals per platform. This PR keeps the checker's own reader
and leaves that change open.

## Testing

- The checker, source-forms and source-text tests pass: 14 tests with 122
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
- With the checker as 2dc5b69c82 has it, the new tests make the nested
  splice throw, which stops the whole fixture. With only that throw patched out, 8 assertions fail. A file
  does not read once per platform. A parameter bound on one platform
  hides a use on the other, and a conditional definition name reads as a
  use of it. Left-alone uses of a conditionally named `guard`, a `reset`
  with conditional parameters and a qualified `check.run_checks` are not
  refused.
- With the checker as b95b240e87 has it, the tests for Copilot's third
  review fail 2 assertions. A `:cljs` `::d/k` resolves through the `:clj`
  alias `d`, so it reads as `:c.d/k`, not `:e.f/k`.
- With the checker as 241deadc07 has it, the tests for Copilot's fourth
  review fail 3 assertions. Left-alone uses of `ai.x.core.run-checks`,
  `Job.` and a C++ `::run_checks` are not refused.
- With `source_forms.clj` as 006901fd67 has it, the test for Copilot's
  fifth review fails 1 assertion. A left-alone use of `finish`, a method
  a changed `extend` installs, is not refused.
- With the checker as dd8339db12 has it, the tests for Copilot's sixth
  review fail 3 assertions. A left-alone use of `settle`, a method a
  changed `cljs.core/extend-type` defines, is not refused. A left-alone
  use of `old-fn`, defined only in a `cljs.core/comment` block, is. A
  call inside a `cljs.core/comment` block reads as a use.
- With the reader as 1ea30704a7 has it, the tests for Copilot's seventh
  review fail 5 assertions. A `#_` before a conditional that gives nothing
  drops that conditional, not the form after it. So a quote of a call
  behind such a discard shows a use. A left-alone use of a name only a
  discarded `defn` defines is refused.
- Without the new de-duplication in `uses`, a use outside any conditional
  is listed once per platform, and its test fails.
- clj-kondo, cljfmt and stratum-lint report nothing on the changed files.
  `bb commit-budget`: 69 of 200 lines for the latest commit.
