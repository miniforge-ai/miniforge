<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references excuses a keyword re-routed through a required namespace

## Overview

The `:stale-references` implement gate denied three correct changes in
the dogfood loop. Each removed a keyword from one file, and another file
still mentioned that keyword. In none of them did the removal break the
other file.

Since this branch opened, `main` changed the gate twice. #2701 split
`stale_references.clj` into namespaces of at most three strata, and #2705
made it count only the keywords a producer writes. #2705 covers run 45.
Runs 30 and 39 are still denied on `main`, because removal is judged per
producer file.

This PR adds one rule on `main`'s layout. A keyword this change
re-routed is not searched and is reported as a warning. The keyword is
now written by a namespace the file requires, and this change either
gave that namespace the keyword or gave the file the require. A def'd
name is never re-routed. Per-file judging, the fail-open guards and
every other rule are unchanged.

## Motivation

- **Run 30.** `:last-error` moved from a hand-built map into
  `phase-result/retry-phase`, which the phase interface requires. The
  gate denied the change. The implementer escaped by writing the tokens
  back as prose, and policy flagged the prose.
- **Run 39.** tui-views moved hand-built `:attention/*` items into a
  derivation in another tui-views file. The keys belong to the unchanged
  `components/schema`. Namespaced keys are searched repo-wide, so the
  denial listed schema and supervisory files.
- **Run 45** (`work/ariadne-run-identity-threading.spec.edn`).
  `dag_sub_workflow.clj` stopped reading `(:branch (:data base-result))`
  and used an accessor instead. On `main` this passes: `:data` was only
  read, so #2705 does not count it as removed. Its shape is kept here as
  a test beside the other two.

## Decision

The card offered three options. This PR ships the route rule, which
infers what (a) would declare. (b) and (c) are superseded by #2705.

- **(a) Explicit declaration in the implement artifact: rejected.** The
  implementer has no channel for one. `handle-submit`, the artifact
  metadata channel, was removed
  (`bases/mcp-context-server/.../context_cache.clj`), and models ignored
  the opt-in submit tool (84:0 in dogfood,
  `components/agent/.../artifact_session/cli_config.clj`). Shipping only
  the gate half would add a path nothing reaches (`no-dead-code`).
  The route rule infers the declaration instead, with one constraint. A
  rule that excused any keyword some required namespace writes would
  pass real renames, the trap-bench one included: the ledger's sibling
  `report.clj` writes `:skipped` in another sense. So the route counts
  only when this change made it: it added the keyword to the carrier,
  or it added the require.
- **(b) The hit line must name the producer, and (c) a key read from
  another family's call result belongs to that family: superseded.**
  Both targeted run 45, a key the producer only read. Earlier heads of
  this branch narrowed such a key's hits to lines that call into the
  producer's family. #2705 instead does not count a read key at all, as
  agreed with the operator for findings 83 and 70b. That narrowing is
  dropped here, since on `main` it would never see a read key.

## Changes in Detail

1. **`stale_references/route.clj`** (new, three strata).
   - `required-names` reads the ns form Clojure loads: `platform/read-forms`,
     each reader conditional resolved to `:clj`, and the first `ns` form,
     after any code such as `(set! *warn-on-reflection* true)` or inside
     a top-level `do` (`ns-form`). It expands the `:require` and `:use`
     clauses as `clojure.core/load-libs` does (`ns-libspecs`): a vector
     is a libspec only when its second element is a keyword or absent;
     otherwise it is a prefix vector. `ns` quotes each clause, so
     `(quote a)` is a prefix list that loads `quote.a`, and
     `(comment a)` one that loads `comment.a`. A clause's
     keywords join each of its libspecs' options. An alias-only binding
     (`:as-alias` without `:as`) loads nothing, so it is not a require;
     in a `:use` clause, or with `:reload` or `:reload-all` on the
     libspec or its clause, it loads. A discarded, commented or run-time
     require, or a namespace quoted as data, routes nothing.
     `platform`'s placeholder namespaces keep `#{::report/x :report/x}`
     two keywords, so such a file still reads. It is nil, unknown, when
     the content cannot be read or holds no ns form `ns-form` finds, such
     as one inside a `let`: a producer whose base is unknown gains no
     require.
   - `carried-keywords` gives the keywords a namespace writes in the
     code Clojure loads (`written-keywords` over `positions/children`).
     A key a fn destructures is not carried: its callers write it. Nor
     is a `defmethod`'s dispatch value, which the method reads. A
     `(comment ...)` body, a `#_` form, a `:cljs` branch, a docstring
     and a read carry nothing; a quoted `(comment ...)` is data, so its
     keys are carried. `::a/k` reads through the ns form's name and
     aliases, both `:as` and `:as-alias` when a libspec gives both, so
     `::k` in `a.b` carries `:a.b/k`. It is nil when the content cannot
     be read.
   - `carrier-of-ns` takes the one worktree source that can declare a
     required namespace, when its parsed ns form does (`declared-ns`),
     so `(ns, a.b)` and a comment naming another namespace do not hide
     it. Where several can, which one Clojure loads turns on the
     classpath, so none is a carrier. It gives the keywords the carrier
     writes now, and every keyword its base names in all it reads, with
     nothing stripped, as written and as each platform reads it, as
     `produced/names` reads them (`base-names` over
     `produced/named-keywords`, which walks tagged literals and adds the
     keys a map destructures, so a `:keys` vector a reader conditional
     chooses names its keys). An auto-resolved base keyword, `::s/k`,
     names `k` in every namespace, whatever alias it reads through, so a
     run-time `(alias 's 'shared)` or a `:cljs`-only alias hides
     nothing. So a key the
     base built through a call such as `hash-map`, a destructuring
     default, a tagged literal or syntax-quote output, held as a `case`
     constant or in a comment, or only read, does not seem gained. The
     base is the base tree's one such source, wherever it was, so a
     carrier moved from `.cljc` to `.clj` does not seem to gain its
     keywords; it is unknown unless that source declares the namespace.
     `carries-route?` holds when the carrier writes the token now and
     either named it nowhere at the base, by its namespace or through
     any alias, or was not required before. An
     unknown base, of the carrier or of the producer's requires, gains
     or adds nothing.
2. **`stale_references/check.clj`**. `producer-removals` and
   `judged-removals` replace `removed-per-file`. Each removed token
   carries the carrier the change routed it through, if any
   (`route-carrier`). A token some producer removed without a route is
   a candidate, in `removed-per-file`'s order, capped at `max-tokens`
   once routed tokens are out. A token every
   remover routed is not searched; each route becomes a
   `:stale-references-rerouted` warning. The result carries the warnings
   beside any errors. A producer's requires are read once, and only
   for a removed keyword: a def'd name reads no carrier.
3. **`stale_references/platform.clj`**: `read-forms` gains an
   alias-map arity. Its one-arity form reads as before.
4. **`stale_references/repo.clj`**: `source-paths` and
   `base-source-paths`, the paths that can declare a namespace now and
   at the base. A staged or committed move lists only its destination
   among the changed paths.
5. **`stale_references.clj`**: `import-needles` also opens a prefix list,
   `(family`, for a dotted family. Before, an importer requiring through
   `(:require (ai.m.c [interface :as c]))` was never searched. An undotted
   family would also open every call to a function of that name.
   `removed-tokens` no longer caps each producer at `max-tokens`, so
   routed keys cannot crowd an unrouted one out of the search.
6. **`en-US.edn`**: `:stale-references/rerouted`.

## Limits

- A move into a namespace the file already required, and that already
  wrote the keyword, stays denied. That shape is the trap-bench
  coincidence, and the gate cannot tell the two apart.
- A change that adds a require to a namespace already writing the old
  keyword is excused, even if the keyword was renamed.
- Only the ns form's `:clj` requires route. A run-time `(require ...)`,
  bb.edn's `:requires`, a require in a `:bb` or `:cljs` branch, and every
  require of a file edamame cannot read route nothing. Likewise only a
  carrier's `:clj` code carries a key. Such a move stays denied.
- A carrier writes only what #2705's positions call written. A keyword
  it returns bare, outside a map, vector or set, is not carried, so that
  move stays denied. An unquoted `(comment ...)` form is read as
  `clojure.core/comment`, whose body never runs; a quoted one, or one
  in an ns form, is data.
- `::alias/k` with an alias the carrier's `:clj` ns form does not bind
  is not carried.
- An auto-resolved keyword in a carrier's base, `::s/k`, names `k` in
  every namespace, so that carrier routes `:other/k` only through a new
  require.
- A carrier no base source declares carries nothing at the base, so it
  routes only through a new require. A require that named the namespace
  before it existed stays denied. A carrier whose base named the
  keyword in any way, even only reading it, in a comment or on another
  platform, also routes only through a new require.
- A key a carrier's base built from a string, `(keyword "k")`, is not
  named there, so rewriting it as `:k` looks like a gain.
- Known since Copilot's reviews of b6f9a65 and 587211f, and left
  unfixed under the approved budget cap. A rename beside any of these
  rewrites is excused as a warning:
  - A producer base is read by its first ns form, but Clojure
    evaluates each one. With `(ns a)` before
    `(ns a (:require [b]))`, merging the two makes `b` look newly
    required.
  - A carrier base's metadata is not read. A key held only there,
    `(def sample ^{:skipped 0} {})`, looks gained when the carrier
    writes it directly.
  - A carrier's `::k` in a form before its ns form is read in the
    namespace that form declares, but Clojure reads it in the namespace
    current at load time. Adding `(def sample {::k 0})` there looks
    like a gain of the declared namespace's `k`.
- A namespace with more than one non-test source that can declare it,
  such as a `.clj` beside a `.cljc` or a copy under `doc/`, is no
  carrier. No namespace in this repo has more than one under a `src`
  root.
- From #2705, not this PR: a producer's read keys are not counted. A
  renamed option a producer only reads, `(:timeout opts)`, passes while
  callers still pass `{:timeout 5}`. Earlier heads of this branch denied
  that case.
- Follow-up, already on `main`: `import-needles` matches a family as a
  prefix, so `[ai.miniforge.workflow` also matches
  `ai.miniforge.workflow-foo`.
- Follow-up, already on `main`: `worktree-changed-paths` keeps git's
  rename detection, so a producer that an earlier attempt moved and
  edited, at 50% similarity or more, lists only its destination. The
  destination has no before-content, and an empty retry passes a key
  renamed in the move.

## Testing Plan

1. **`stale_references_test.clj`**: Layer 0 tests for `import-needles`,
   `required-names` and `carried-keywords`, and nine end-to-end checks
   on a temp git repo:
   - run 30: `check-passes-a-key-moved-into-a-required-constructor`,
     also while the constructor's file moves from `.cljc` to `.clj`, in
     the worktree and committed by an earlier attempt, and where the
     producer only aliased the constructor before (`:as-alias` to `:as`)
   - run 39: `check-passes-schema-keys-moved-to-a-newly-required-file`,
     also with a comment naming another namespace, or code, ahead of the
     carrier's ns form
   - run 45: `check-passes-a-file-that-stops-reading-another-components-key`
   - the trap-bench rename stays denied where the producer already
     required a sibling that writes `:skipped` in another sense. It
     stays denied where that sibling gains `:skipped` only in a `#_`
     form, a `(comment ...)` body, a `:cljs` branch, a read, a
     destructured argument or a `defmethod` dispatch value. It stays
     denied, for `:shared/skipped`, where the sibling's base wrote
     `::s/skipped` through a run-time `(alias 's 'shared)` or a
     `:cljs`-only alias. It stays denied where the ledger drops
     `#{::report/x :report/x}`. It stays denied where a cleanup makes the
     sibling's unreadable base readable, makes the ledger's own base
     readable, or rewrites the sibling's ns form from `(ns, ...)` or from
     behind a comment naming another namespace. It stays denied where a
     cleanup rewrites the sibling's `'(comment {:skipped 0})` as
     `'{:skipped 0}`, its `` `{:skipped 0} `` or `(hash-map :skipped n)`
     as a map literal, `{n :skipped}` as `(assoc {} n :skipped)`,
     `{:keys [skipped]}`, or `{:keys #?(:clj [skipped] ...)}`, as
     `{:skipped skipped}`, a `:skipped` destructuring default as a `get`
     default, or a `case` constant grouped as `(comment {:skipped 0})` as
     `({:skipped 0} comment)`,
     where it keeps
     `#my/config {:skipped 0}` unchanged, where a `.cljc` or a `doc/`
     copy beside the sibling's `.clj` gains `:skipped`, alone or with the
     `.clj`, where a cleanup makes the sibling's `.clj` readable beside a
     `.cljc`, where the sibling's base declared another namespace, and
     where the ledger moves code from before its ns form to after it:
     `check-denies-a-rename-a-required-namespace-already-carried`
   - the same rename, where the producer gains no real require: an
     alias-only binding, a quoted symbol, a `#_` or commented require,
     a `:use` with `:as-alias`, or an `:as-alias` with `:reload-all`,
     rewritten as a require, an ns form unwrapped from a top-level `do`
     or a `let`, `(quote report)` or `(comment report)` rewritten as
     `[quote.report]` or `[comment.report]`, or a prefix-list or
     prefix-vector require rewritten in full:
     `check-denies-a-rename-whose-producer-gains-no-require`
   - the same rename, while a required carrier moves unchanged from
     `.cljc` to `.clj`, in the worktree and committed by an earlier
     attempt: `check-denies-a-rename-beside-a-carrier-moved-to-clj`
   - `check-denies-a-def-moved-to-a-required-namespace`, reading no
     carrier
   - `check-finds-an-importer-that-requires-through-a-prefix-list`
   - the rename beside 24 longer keys routed to a newly required
     namespace: `check-denies-a-rename-beside-more-routed-keys-than-the-cap`
2. **`stale_references_scope_test.clj`**: the per-producer removal tests
   go through `producer-removals` and `judged-removals`, and a routed
   token that another producer still owes stays a candidate.
3. **Mutations, each reverted.** Thirty-nine mutants were run against
   these tests, and each failed them:
   - no route at all;
   - a per-producer cap before routing;
   - a quoted libspec unwrapped;
   - a carrier base read for its writes only, walked blind to tagged
     literals and `:keys`, read with comments stripped, or read raw only,
     not as each platform reads it;
   - a carrier base's auto-resolved keyword kept under its alias, or
     not matched by name;
   - a `defmethod`'s dispatch value read as written, or its body
     dropped;
   - an ns form's `(comment ...)` prefix list stripped;
   - a libspec's `:reload`, or `:reload-all`, ignored;
   - a clause's flags ignored, or its head not read as one;
   - a readable producer base with no ns form read as requiring nothing;
   - `:use` read as loading nothing;
   - `:use` with `:as-alias` read as loading nothing;
   - a top-level `do` left closed;
   - the first of several candidate sources taken;
   - a base declaring another namespace read as known;
   - def'd names reading carriers;
   - one alias read per libspec;
   - a `comment` stripped inside a quote;
   - the ns form taken as the first form;
   - an unknown producer base read as requiring nothing;
   - an alias-only binding read as loading;
   - a carrier's namespace found by text match;
   - routes not reported;
   - an owed token reported as re-routed;
   - an unreadable base gaining every key;
   - a carrier's base read from worktree paths;
   - `comment` bodies kept;
   - every platform loaded;
   - destructured keys carried;
   - auto-resolved keywords left unresolved;
   - an alias read as its own namespace;
   - no prefix-list needle.

4. All 340 gate tests pass, with 1347 assertions; the two namespaces
   above hold 44 tests with 218 assertions. clj-kondo reports no
   findings, and stratum-lint reports none on the changed namespaces.
   `required-names`, `carried-keywords` and `base-names` read all 4064
   `.clj` and `.cljc` files under `components`, `bases`, `projects` and
   `development` without an error.

## Deployment Plan

Ships with the next build. No configuration or data migration.

## Related Issues/PRs

- Supersedes the "Decide how stale-references treats a key move" card.
- Built on #2701 (the gate split into namespaces) and #2705 (only
  written keywords count), which covers run 45.
- Merged with #2680 (stale-references reads a producer's code, not its
  docstrings and comments).
- Earlier fixes to this gate: #2609, #2613, and the task-base fix
  (`docs/pull-requests/2026-12-04-claude-stale-refs-task-base-1796409981.md`).

## Checklist

- [x] All three dogfood shapes pass, and the trap-bench rename is still denied
- [x] Fail-open guards and per-file judging unchanged
- [x] Every changed namespace within three strata
- [x] Commit budgets checked; each commit is under 200 reportable lines
- [x] The PR is 615 reportable lines, 15 over the 600 budget, under a
  `MINIFORGE_PR_BUDGET_OVERRIDE` line in the PR description that the
  operator approved for the round-22 fixes. Any later finding is
  recorded under Limits instead of growing the PR.
