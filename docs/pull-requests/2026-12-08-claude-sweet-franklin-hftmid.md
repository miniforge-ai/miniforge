<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references reports a key the change re-routed instead of denying it

## Overview

The `:stale-references` implement gate fails a change that removes a
keyword from a producer's code while a file outside the change still
references it. Two correct dogfood changes were denied because the
keyword had moved into a namespace the producer requires: the producer
still hands it to its callers, through that namespace.

The gate now treats such a keyword as **re-routed**. It is not searched,
and the gate reports it as a `:stale-references-rerouted` warning, on a
pass and on a fail. A keyword counts as re-routed when:

1. the carrier, a namespace in the producer's `ns` form `:require`,
   produces the keyword now, and
2. this change made the route: it gave the carrier the keyword, or gave
   the producer the require.

A def'd name is never re-routed. Every other part of the gate is
unchanged.

## Motivation

1. **Run 30.** `:last-error` moved from a hand-built map in the phase
   interface into `phase-result/retry-phase`, which the interface
   requires. The gate denied the change. The implementer escaped by
   writing the tokens back as prose, and policy flagged the prose.
2. **Run 39.** tui-views moved hand-built `:attention/*` items into
   another tui-views file the producer newly requires. Namespaced keys
   are searched repo-wide, so the denial listed schema and supervisory
   files.

## Decision

1. **Explicit declaration in the implement artifact: rejected.** The
   implementer has no channel for one. `handle-submit`, the artifact
   metadata channel, was removed (PR 1125), and models ignored the
   opt-in submit tool. The route rule infers the declaration instead.
2. **Why the change must make the route.** In a text scan of
   `components/*/src` and `bases/*/src`, 38% of a file's bare keywords
   and 22% of its namespaced keywords, on average, already appear in some
   namespace it requires. A rule that excused any keyword found in a
   required namespace would pass real renames, including the trap-bench one, where the ledger renames
   `:skipped` beside a required sibling that uses `:skipped` in another
   sense.
3. **The read-only rule was dropped.** An earlier version of this PR
   also narrowed a keyword the producer only read, as `(:data r)`, for
   dogfood run 45. PR 2705 (merged) settled that case on `main`: only the
   keywords a producer produces count, so a removed read is not a
   removal (`check-passes-a-removed-read`). The read-only rule, its
   alias-line predicate, its message and its tests are gone, and so are
   the two Copilot findings on that predicate.

## Changes in Detail

1. **`stale_references/route.clj`** (new).
   1. `required-names` gives the namespaces a file's `ns` form requires.
      It reads the file with `platform/clj-forms` and expands each
      `:require` clause the way `clojure.core/load-libs` does
      (`libspec-names`): a vector is a libspec only when its second
      element is a keyword or absent, otherwise it is a prefix vector. A
      discarded, commented, run-time or quoted require routes nothing.
   2. `carrier` reads a required namespace's source (`repo/ns-source`)
      and the keywords it produces before and after
      (`produced/loaded-keywords`).
   3. `carries-route?` holds when the carrier produces the token now and
      either the carrier's readable before lacked it or the producer did
      not require the carrier before. A carrier whose before is missing or
      unreadable gained nothing.
   4. `carrier-of` takes a producer's before and after and returns a
      function from a removed token to the carrier's path, or nil. It
      reads requires and carriers once per producer, only when asked.
2. **`stale_references/check.clj`.** `removed-per-file` takes a
   `carrier-of` function and returns `:candidates`, the tokens some
   producer removed without a route (same order and cap as before), and
   `:rerouted`, `{:token :producer :carrier}` for each route of a token
   no producer still owes. A token one producer re-routed and another
   removed outright stays a candidate. `check-stale-references` searches
   only the candidates and adds a warning per route.
3. **`stale_references/repo.clj`.** `ns-source` finds the worktree
   source that declares a namespace and takes its before-content from
   wherever the base tree declared it (`base-source-paths`). A carrier
   moved from `.cljc` to `.clj`, in the worktree or committed by an
   earlier attempt, keeps its before and does not seem to gain its keys.
4. **`stale_references/produced.clj`.** `loaded-keywords` gives the
   keywords a file produces (`form-keywords`, the model PR 2705 added)
   in the `:clj` branch, outside `(comment ...)` bodies. A key a carrier
   gains only in a docstring, a comment, a `#_` form, a `comment` body
   or a `:cljs` branch does not carry it.
5. **`stale_references/platform.clj`.** `clj-forms` gives a file's forms
   with each reader conditional resolved to its `:clj` branch.
6. **`stale_references.clj`.** `import-needles` also opens a prefix
   list, `(family`, for a dotted family, so an importer that writes
   `(:require (ai.m.c [ledger :as l]))` is a consumer. An undotted
   family would also open every call to a function of that name.
7. **`gate/messages/en-US.edn`.** `:stale-references/rerouted`.
8. **Copilot finding 1** (on `required-names`). The earlier version read
   the `ns` form with `:auto-resolve name`, so `::report/x` and
   `:report/x` read as the same keyword. A file holding
   `#{::report/x :report/x}` failed to read, and its requires were lost.
   `required-names` now reads through `platform/read-forms`, whose
   auto-resolve placeholder no keyword literal can name, the same
   approach as `edited-forms`. The set reads as two elements.

## Limits

1. A move into a namespace the producer already required and that
   already produced the keyword stays denied. That shape is the
   trap-bench coincidence, and the gate cannot tell the two apart.
2. A change that adds a require to a namespace already producing the old
   keyword is excused, even if the keyword was renamed.
3. Only the `ns` form's `:clj` requires route. A run-time `(require ...)`
   call, bb.edn's `:requires`, a require in a `:bb` or `:cljs` branch,
   and every require of a file edamame cannot read route nothing, so such
   a move stays denied as before. Likewise only a carrier's `:clj` branch
   carries a key.
4. Re-routed warnings are not capped.

## Testing Plan

1. `stale_references_route_test.clj` (new), 8 tests:
   1. `required-names-reads-the-ns-form-as-clojure-does`, including
      finding 1's set.
   2. `removed-per-file-holds-a-token-some-producer-still-owes`.
   3. Run 30: `check-reports-a-key-moved-into-a-required-constructor`
      passes and reports both routes; the same move beside a renamed fn
      an importer still calls fails and still reports them.
   4. Run 39: `check-passes-schema-keys-moved-to-a-newly-required-file`.
   5. Denials that must hold: the trap-bench rename beside a required
      sibling that already produced `:skipped`, or gains it only in a
      `#_` form, a `comment` body or a `:cljs` branch, or whose unreadable
      base a cleanup makes readable; the same rename when the producer
      gains no real require (a quoted symbol, a `#_` or commented
      require, a prefix list or prefix vector rewritten in full, finding
      1's set); a carrier moved from `.cljc` to `.clj`, in the worktree
      and as a committed move on an empty retry; a def moved to a
      required namespace.
2. `stale_references_produced_test.clj`:
   `loaded-keywords-are-produced-where-the-jvm-runs`.
3. `stale_references_scope_test.clj`: the per-producer removal tests use
   the new `removed-per-file`; two tests cover the prefix-list needle.
4. Mutations, each reverted, each failing at least one test: no route;
   a route the change did not make; carriers holding def'd names;
   `comment` bodies counted; every platform's branch counted; an
   unreadable before treated as gaining every key; `:auto-resolve name`
   (finding 1); prefix lists not expanded; a token routed by one
   producer and owed by another dropped; a moved carrier's before read
   from its new path.
5. Full gate suite, clj-kondo and stratum-lint: results in the PR
   description.

## Deployment Plan

Ships with the next build. No configuration or data migration.

## Related Issues/PRs

1. Supersedes the "Decide how stale-references treats a key move" card.
2. PR 2705: the produced-keyword model this rule reads carriers with,
   and the fix for run 45.
3. PR 2680: stale-references reads a producer's code, not its
   docstrings and comments.
