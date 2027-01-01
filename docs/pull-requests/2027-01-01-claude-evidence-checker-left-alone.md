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

Its eighth review found three more misreads.

- A syntax-quote expanded before the checker saw it. So in
  ``(defmacro m [ctx] `(do #_(run ~ctx) nil))`` the discarded call read as
  live.
- A `#_` before a conditional's key, as in `#?(#_:x :clj (a) :cljs (b))`,
  took the key's place. The checker then read that conditional on a
  platform of its own, apart from the rest of the file. So an `ns` alias
  such a conditional gave did not resolve `::d/k` elsewhere in the file.
- A quote before a conditional that gives nothing took the conditional,
  not the form after it. So `'#?(:clj (f)) #?(:cljs (run x))` read a live
  `(run x)` on `:cljs`, though Clojure's reader quotes it.

Copilot suggested reading each platform with edamame's own
`:read-cond :allow`. That throws on valid Clojure with a nested
conditional in a branch the platform skips, as
`#?(:clj #?(:clj (resume [s] s)))` read for `:cljs`. Its `#_` before an
empty splice also drops a different form from Clojure's reader:
`(f #_#?@(:clj []) (g) (h))` reads as `(f (g) (h))`, where Clojure reads
`(f (h))`. So the checker keeps its own read of each platform.

Its ninth review found two unquotes the checker missed, both from keeping
a syntax-quote unexpanded. An unquote runs as the syntax-quote builds its
form, so its forms are code. `definitions` skipped the whole syntax-quote,
unquotes too. So ``(def snapshot `~(defn helper [] :new))`` defined no
`helper`, and a left-alone call of it was not refused. A quote in a
template read its unquotes as data. So in
``(defmacro m [ctx] `(quote ~(run ctx)))`` the evaluated `(run ctx)`
showed no use. The review also found that a macro parameter hid the same
name in the template, as `run` in ``(defmacro m [run] `(run ~run))``. A
syntax-quote resolves its template's names in its own namespace, so no
local of the macro hides them.

Its tenth review found that the template mode read a type's method
declarations as uses. In ``(defmacro m [] `(extend-type String P (stop [s#] s#)))``
the method name `stop` showed a use, though outside a template it does
not. The walk now drops a method's name in a template too, and still reads
each unquote in the method's body as code.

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
- **Discards and reader prefixes per platform.** A `#_` whose discarded
  form reads as one form on every platform drops it as the file is read.
  So a `#_` before a conditional's key leaves the key. Any other `#_`
  stays as a mark that holds the discarded form and the next one. Each
  quote, syntax-quote, unquote, `#'`, `@` and tag stays as a mark that
  holds the form it takes. A platform's read drops, or wraps, the next
  form it reads after each mark. Where a conditional gives nothing on that
  platform, that is the form after it, as Clojure's reader does.
- **Syntax-quote.** A syntax-quote stays unexpanded, as
  `(syntax-quote FORM)`. So the names in its template read as code, and a
  `#_` inside it drops its form. A syntax-quote resolves its template's
  names in its own namespace, so no local hides them. A quote or `comment`
  block in a template holds no symbol use, and a definition or a type's
  method there does not use its name. Each unquote is code in the scope around the syntax-quote,
  even inside such a quote or block. Every `(quote ...)` is then a quote
  the source wrote, so the checker no longer marks a reader quote's head.
  A `defn` in a template still defines nothing, as when the template was
  expanded: the macro writes it only where the macro is used. A `defn` in
  an unquote does define its name, since the unquote runs as the
  syntax-quote builds its form.
- **Aliases per platform.** Each platform's read resolves `::k` and `::a/k`
  through the `ns` form as that platform reads it. So an alias a reader
  conditional gives resolves to that platform's namespace.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/src/ai/miniforge/agent/reviewer/criteria_evidence.clj` | `findings` takes the left-alone map. New `definitions` and `defined-in` collect the names the changed files define, and treat each word of a changed file not read as Clojure as defined. A qualified name or a constructor counts by its last part. `entry-problem` reads a cited file from either map, refuses a left-alone use of a changed definition, skips only a Clojure file's keywords, and refuses a `:file` citation of a file the change did not add or edit. A rich comment block's head is read through `core-form?`. `definitions` skips a syntax-quote's template, as it skips a quote, but reads each unquote the template leaves, since that runs as the syntax-quote builds its form |
| `components/agent/src/ai/miniforge/agent/reviewer/source_platforms.clj` | New. `platforms` gives the platforms the reader conditionals in a file name, and `platform-read` gives forms read with their reader conditionals kept as one platform reads them. `discarded` drops a `#_` whose form reads as one form on every platform and marks any other, and `prefixed` marks a reader prefix with the form it builds. A platform's read drops, or wraps, the next form it reads after each mark |
| `components/agent/src/ai/miniforge/agent/reviewer/source_forms.clj` | New `definition-heads`, the core heads that define a name inside another form, and `defined-methods`, the methods a type, protocol or `extend-type` form names and the keys of an `extend` call's method maps. `read-forms` keeps each `#_` as `discarded` marks it and reads each platform through `platform-read`, with `::` aliases from that platform's `ns` form, in place of `top-level`, which gave a top-level conditional's branches. The walk's reader-conditional clause goes, and `uses` lists each place once. `core-form?` becomes public and takes a head qualified with `cljs.core` too. `literal-quote` goes: each reader prefix reads through `platforms/prefixed`, with `source-prefixes/heads` naming the head it builds, and a syntax-quote stays unexpanded. `quoted?` takes every `(quote ...)`. The walk reads a syntax-quote's template in a mode of its own: no local hides a name there, a quote or skipped form holds no symbol use, a definition or a type's method does not use its name, and each unquote is code in the scope around the syntax-quote. New `method-bodies` gives a type form's parts with each method's name dropped |
| `components/agent/src/ai/miniforge/agent/reviewer/source_bindings.clj` | `binds?` loses its reader-conditional clause, which no read form holds now |
| `components/agent/src/ai/miniforge/agent/reviewer/source_prefixes.clj` | New. `heads` gives the head each reader prefix builds its form with. `template-walks` gives each part of a syntax-quote's template with the mode it reads in, and `unquoted` gives the forms a syntax-quote evaluates as it builds its template |
| `components/agent/src/ai/miniforge/agent/reviewer/source_scope.clj` | The `walks` docstring names the template mode |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test.clj` | A use in a left-alone file holds, unless it names a var or method a changed file defines: at top level, in a reader conditional inside a `do`, in a definition's initializer, or in an `extend-type`, directly or in a reader conditional, nested or spliced, or named or given parameters by one, or in an `extend`'s method map, or in a form whose head is qualified with `cljs.core`, or by a dotted name or a record's constructor. So does a `defstruct` or `definline` in an initializer, and any word of a changed script or a changed Clojure file that does not parse, cited whole or as a qualified name's last part, a C++ `::` name too. So does a `defn` a syntax-quote's unquote holds. A keyword use holds, and so does a use of a var defined only in a `cljs.core/comment` block or a `defn` every platform discards or a syntax-quote template holds. A call every platform discards or quotes, or a discarded call in a syntax-quote, is no use. A `:file` citation of a left-alone or deleted file does not, and a file in neither map is not found |
| `components/agent/test/ai/miniforge/agent/reviewer/criteria_evidence_test_support.clj` | The changed file gains the definitions those tests cite, a record, an `extend`, a `cljs.core` form and a discarded `defn` and call among them, a macro whose syntax-quote discards a call, a macro whose template defines a function, a `def` whose syntax-quote unquotes a `defn`, and a call quoted behind a conditional. The change gains a deleted file. Three left-alone files: Clojure, Python and C++ |
| `components/agent/test/ai/miniforge/agent/reviewer/source_forms_test.clj` | A file reads once per platform, taking `:default` where a platform has no branch. A method a reader conditional holds, or whose parameters one gives, is no call of its name. A conditional binds and names per platform, a use outside any conditional is one place, and `::a/k` resolves through the alias that platform's `ns` form gives. A use inside a `cljs.core/comment` block, or hidden by a `cljs.core/let` local, is none. A `#_` before a conditional a platform reads as nothing drops the form after it on that platform, once for each `#_`. A `#_` before a conditional's key leaves the key, for the form order and for an `ns` alias the conditional gives. A quote or tag before a conditional a platform reads as nothing takes the form after it. A discarded call in a syntax-quote is no use. In a template a macro parameter hides no name, and an unquote inside a quote or `comment` block is a use. A template definition's name, and a call in a template's `comment` block, are not. Nor is a method's name in a template's `extend-type`, `defrecord` or `reify`, or the record's name, though a call in an unquote in the method's body is |
| `components/agent/test/ai/miniforge/agent/reviewer/source_prefixes_test.clj` | New. `unquoted` gives a syntax-quote's own unquotes and a doubled unquote inside a nested syntax-quote, not the nested one's own |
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
drops pairs the rest of its forms wrongly on that read. A syntax-quote's
template reads as code, even where a macro builds data from it.

clj-kondo's analysis could replace this reader, since it already reads
reader conditionals per platform. This PR keeps the checker's own reader
and leaves that change open.

## Testing

- The checker, source-forms, source-prefixes and source-text tests pass:
  15 tests with 139 assertions and 0 failures. They are
  `criteria-evidence-test`, `source-forms-test`, `source-prefixes-test` and
  `source-text-test`, under `ai.miniforge.agent.reviewer`.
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
- With the reader as 33b6c5c6d6 has it, the tests for Copilot's eighth
  review fail 7 assertions. A discarded call in a syntax-quote, and a call
  a quote takes behind a conditional, show a use, and their left-alone
  citations are not refused. A `#_` before a conditional's key misorders
  the file's forms and misses the alias that conditional gives.
- Without `syntax-quote` among the heads `definitions` skips, a
  left-alone use of `spawned`, which only a syntax-quote template defines,
  is refused, and its test fails.
- With the checker as ab7349ac3b has it, the new tests fail 4 assertions.
  An unquote in a template's quote or `comment` block shows no use, and a
  macro parameter hides the same name in its template. A left-alone use of
  `snapshot-fn`, which only an unquote in a changed syntax-quote defines,
  is not refused.
- The template mode has its own clauses for a definition and a skipped
  form. Without them, 2 assertions fail: a template `defn`'s name and a call
  in a template's `comment` block read as uses.
- With `source_forms.clj` as 52bea92852 has it, the tests for Copilot's
  tenth review fail 2 assertions. A method's name in a template's
  `extend-type`, `defrecord` or `reify` reads as a use.
- Without the clause that drops a type definition's name in a template, 1
  assertion fails: a template `defrecord`'s name reads as a use.
- A scan read all 6648 Clojure files in the repository with the reader as
  33b6c5c6d6 has it and as this PR has it. Every file read on both, and
  none changed from readable to unreadable.
- Without the new de-duplication in `uses`, a use outside any conditional
  is listed once per platform, and its test fails.
- clj-kondo, cljfmt and stratum-lint report nothing on the changed files.
  `bb commit-budget`: 11, 89 and 21 of 200 lines for the three latest
  commits.
