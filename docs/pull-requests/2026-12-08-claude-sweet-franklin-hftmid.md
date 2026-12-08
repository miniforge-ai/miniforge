<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references excuses a re-routed key and narrows a read-only one

## Overview

The `:stale-references` implement gate denied three correct changes in
the dogfood loop. Each removed a keyword from one file, and another file
still mentioned that keyword. In none of them did the removal break the
other file.

The gate now judges two kinds of removal more narrowly and reports each
as a warning instead of a denial:

- **Re-routed keyword.** The keyword is now in a namespace the file
  requires, and this change either added the keyword to that namespace
  or added the require. Its consumers are not searched. A def'd name is
  never re-routed.
- **Read-only keyword.** The file only called the keyword, as
  `(:data r)`. An importer's line counts only when that line also calls
  into the producer's family through an alias the importer binds.

Per-file judging, the fail-open guards and every other rule are
unchanged.

## Motivation

- **Run 30.** `:last-error` moved from a hand-built map into
  `phase-result/retry-phase`, which the phase interface requires. The gate
  denied the change. The implementer escaped by writing the tokens back
  as prose, and policy flagged the prose.
- **Run 39.** tui-views moved hand-built `:attention/*` items into a
  derivation in another tui-views file. The keys belong to the unchanged
  `components/schema`. Namespaced keys are searched repo-wide, so the
  denial listed schema and supervisory files.
- **Run 45** (`work/ariadne-run-identity-threading.spec.edn`).
  `dag_sub_workflow.clj` stopped reading `(:branch (:data base-result))`
  and used an accessor instead. The gate denied it, listing eight
  importers of `ai.miniforge.workflow` that use `:data` in maps of their
  own.

## Decision

The card offered three options. This PR combines the mechanical parts of
(b) and (c) and does not ship (a).

- **(a) Explicit declaration in the implement artifact: rejected.** The
  implementer has no channel for one. `handle-submit`, the artifact
  metadata channel, was removed
  (`bases/mcp-context-server/.../context_cache.clj`), and models ignored
  the opt-in submit tool (84:0 in dogfood,
  `components/agent/.../artifact_session/cli_config.clj`). Shipping only
  the gate half would add a path nothing reaches (`no-dead-code`).
  Inferring the declaration instead is what the route rule does, with a
  constraint the inference needs. Across `components/*/src` and
  `bases/*/src`, 43% of a file's bare keywords and 28% of its namespaced
  keywords already appear in some namespace it requires (16% and 6% in
  another component's namespace). A rule that excused any keyword found
  in a required namespace would therefore pass real renames, including
  the trap-bench one. The route counts only when this change made it:
  it added the keyword to the carrier, or it added the require.
- **(b) The hit line must name the producer: applied to read-only keys
  only.** For run 45 it removes every hit: none of the 11 importer files
  that mention `:data` mention it on a line that calls through a
  `ai.miniforge.workflow` alias. Applied to every bare keyword, it would
  also drop a hit on a key the producer builds and a consumer reads
  through a local binding. That is the trap-bench consumer: bb.edn's
  `codex-gap-report` reads `(keep :skipped (concat reads consults))`
  on a line that names no alias. It also leaves run 39 denied, because
  namespaced keys are searched repo-wide.
- **(c) A key read from another family's call result belongs to that
  family: replaced by its mechanical core.** In run 45 the call result is
  bound in a `cond`, so attributing the key to `dag-executor` needs data
  flow analysis. The read-only test does not: a key the file only calls
  is a key it reads, and its consumers are callers that hand it a map.

## Changes in Detail

1. **`components/gate/src/ai/miniforge/gate/stale_references.clj`**
   - `producer-removals` replaces `removed-per-file`. It returns one entry
     per token a producer removed, with `:read-only?` and `:carrier`.
     `judged-removals` splits the entries into candidates, which are
     tokens some producer still owes, and re-routed entries. Candidates
     keep the order and cap that `removed-per-file` had.
   - `route-carrier` resolves the namespaces a producer requires once per
     producer, to worktree sources (`source-paths`, `ns-source-paths`,
     `carrier-of-ns`), and applies `carries-route?`. Re-routed entries
     join the gate's findings as `:stale-references-rerouted` warnings.
   - Source is read as data with edamame (`source-forms`), not matched as
     text. All 3999 `.clj` and `.cljc` files under `components`,
     `bases`, `projects` and `development` read whole, with either
     reader-conditional setting below.
   - Removed tokens and survives-in compare code text (`code-text`,
     from #2680), so a docstring that names a key neither provides nor
     keeps it. A carrier compares the keywords its forms use in the
     `:clj` branch, the one Clojure loads (`keyword-use-map`), so a key in
     a docstring, a comment, a `#_` form, a `(comment ...)` body or a
     `:cljs` branch does not carry it. A carrier whose base cannot be read gained
     nothing: making it readable does not make its keys look new. `keyword-use-map`, `read-only-keywords` and
     `required-names` read the raw source: `code-text` blanks every
     string to `""` and every character literal to a space, so a set or
     map of string literals would read as duplicate keys, a map of
     character literals as an odd count, and edamame would reject the
     whole file.
   - `required-names` takes the ns form's `:clj` branch and expands its
     `(:require ...)` clauses the way `clojure.core/load-libs` does
     (`ns-libspecs`): a vector is a libspec only when its second element
     is a keyword or absent; otherwise it is a prefix vector. Comments,
     `#_` forms, a namespace quoted as data and a run-time `(require ...)`
     call route nothing. `route-carrier` reads the producer's requires
     once. `carrier-of-ns` takes a carrier's before-content from wherever
     its namespace was declared in the base tree (`base-source-paths`),
     so a carrier moved from `.cljc` to `.clj` does not seem to gain its
     keywords. A staged or committed move lists only its destination in
     the change, so the base path comes from the tree, not the worktree.
   - `read-only-keywords` walks the producer's forms once
     (`keyword-uses`). A keyword is read-only when every use heads a list
     that is evaluated, in every reader-conditional branch and in
     metadata. A `#?@` splice walks each branch's elements, so a
     list-valued branch, `#?@(:clj (:k 0))`, is data, not a call. A
     `case` whose clauses hold a splice is all data: the reader has not
     paired its tests and results. A list headed by a reader
     conditional, `(#?(:clj quote) (:k))`, is data: the reader has not
     chosen its head. A `(comment ...)` body never runs, so its keywords
     neither make a key read-only nor stop it being read-only; a key used
     only there is not read-only. A
     quoted or syntax-quoted keyword and a `case` test constant are
     data. An auto-resolved keyword resolves through the ns
     form's name and aliases, so `::s/timeout` and `:ai.m.schema/timeout`
     are one keyword. None of the 745 files that use `::` keywords
     changes its read-only set, and none becomes unreadable. Compared with the text match it replaces, across
     the repo's source files: 860 keywords become read-only because their
     other occurrences are in docstrings, comments, strings or
     `(comment ...)` bodies, and 202 stop being read-only (called only in
     a docstring or a `(comment ...)` body, or used as data: quoted, a
     `case` constant, a reader-conditional feature key, a type-hint
     `:tag`).
   - `token-finding` applies the alias-line predicate (`family-line-pred`,
     `family-aliases`, `names-family?`) to read-only candidates. When it
     sets every hit aside, it reports the set-aside files as a warning.
     `family-aliases` adds the aliases the ns form binds in its `:clj`,
     `:cljs` or `:bb` branch, prefix lists and prefix vectors included,
     to the flat `[family... :as alias]` text a run-time or bb.edn
     require writes.
   - `import-needles` also opens a prefix list, `(family`, for a dotted
     family. An undotted one would also open every call to a function of
     that name.
   - `stale-error` is the old inline denial map, unchanged.
   - The result carries `:warnings` on pass and on fail, the same key the
     fail-open guards use.
2. **`components/gate/resources/config/gate/messages/en-US.edn`**:
   `:stale-references/rerouted` and `:stale-references/read-only`.
3. **SL003.** `stale_references.clj` already spans 6 layers on `main`. The
   commits use `MINIFORGE_STRATUM_BUDGET_MODE=warn`, as #2609 and #2613
   did, and add no layer.

## Limits

- A move into a namespace the file already required and that already
  carried the keyword stays denied. That shape is the trap-bench
  coincidence, and the gate cannot tell the two apart.
- A change that adds a require to a namespace already carrying the old
  keyword is excused, even if the keyword was renamed.
- A read-only option key renamed while a caller builds the options map
  on a different line from the call escapes. So does a caller that names
  the family through a `:refer`'d name or a fully qualified name, or a
  run-time require that writes `:refer` before `:as`.
- A keyword inside a string is not a use: EDN text read at run time
  that builds a key does not stop that key being read-only.
- `::alias/k` resolves through the aliases the ns form binds in its
  `:clj` branch. A file that uses an alias bound only in another branch
  or at run time cannot be read, so it has no read-only keywords. An
  alias that names a different namespace in another branch resolves as
  in `:clj`.
- Only the ns form's `:clj` requires route. A run-time `(require ...)`
  call, bb.edn's `:requires`, a require in a `:bb` or `:cljs` branch,
  and every require of a file edamame cannot read whole route nothing,
  so such a move stays denied as before. Likewise only a carrier's
  `:clj` branch carries a key: a key moved into a `:bb` or `:cljs`
  branch stays denied.
- A `(comment ...)` form is read as `clojure.core/comment`, whose body
  never runs, even in a file that excludes it and defines its own.
- Follow-up, already on `main`: `import-needles` matches a family as a
  prefix, so `[ai.miniforge.workflow` also matches
  `ai.miniforge.workflow-foo`.
- Follow-up, already on `main`: `worktree-changed-paths` keeps git's
  rename detection, so a producer that an earlier attempt moved and
  edited, at 50% similarity or more, lists only its destination. The
  destination has no before-content, and an empty retry passes a key
  renamed in the move.

## Testing Plan

1. **`stale_references_test.clj`**: one Layer 0 test for
   `read-only-keywords`, `required-names` and `import-needles`
   (`read-only-keywords-and-required-names`, which includes an
   auto-resolved keyword beside its explicit spelling), and nine
   end-to-end checks
   on a temp git repo:
   - run 30: `check-passes-a-key-moved-into-a-required-constructor`.
     Its producer, like run 45's, also holds a set of string literals,
     which `code-text` would turn into duplicate keys.
   - run 39: `check-passes-schema-keys-moved-to-a-newly-required-file`
   - run 45: `check-passes-a-file-that-stops-reading-another-components-key`
   - the trap-bench rename, where the producer already required a sibling
     that uses `:skipped` in another sense, a sibling that gains
     `:skipped` only in a `#_` form, a `(comment ...)` body or a `:cljs`
     branch, or a sibling whose unreadable base a cleanup makes readable:
     `check-denies-a-rename-a-required-namespace-already-carried`
   - the same rename, where the producer gains no real require of the
     sibling: a quoted symbol, a `#_` or commented require, or a
     prefix-list or prefix-vector require rewritten in full:
     `check-denies-a-rename-whose-producer-gains-no-require`
   - the same rename, while a required carrier in another family moves
     unchanged from `.cljc` to `.clj`, in the worktree and committed by
     an earlier attempt, judged on an empty retry against the task base:
     `check-denies-a-rename-beside-a-carrier-moved-to-clj`
   - `check-denies-a-renamed-option-a-caller-passes`, with the caller's
     require flat, with commas around `:as`, as a prefix list, as a
     prefix vector, and as a prefix list inside a `:bb` splice
   - `check-denies-a-renamed-key-the-producer-uses-as-data`: returned
     quoted, quoted through a reader conditional, and matched as a
     grouped `case` constant
   - `check-denies-a-def-moved-to-a-required-namespace`
2. **`stale_references_scope_test.clj`**: the per-producer removal tests
   now go through `producer-removals` and `judged-removals`.
3. **Mutations, each reverted.** Each mutation below made its tests fail:
   - Disabling the route failed runs 30 and 39.
   - Disabling read-only failed run 45.
   - Dropping the "change made it" condition failed the trap-bench test.
   - Routing def'd names failed the def-move test.
   - A line predicate that never matches failed the option-key test.
   - Dropping the prefix-list needle failed the prefix-list option-key
     case; dropping the metadata walk failed the metadata case;
     dropping the `case` rule failed both `case` checks.
   - Deleting the reader-conditional-head rule, the `comment` rule, the
     read-only exemption for `comment` uses, or the carriers' `:clj`
     read each failed its new case.
4. Both namespaces pass: 39 tests, 184 assertions, and `main`'s
   `stale_references_prose_test.clj` passes beside them. clj-kondo reports no
   findings. stratum-lint reports only the pre-existing SL003.

## Deployment Plan

Ships with the next build. No configuration or data migration.

## Related Issues/PRs

- Supersedes the "Decide how stale-references treats a key move" card.
- Merged with #2680 (stale-references reads a producer's code, not its
  docstrings and comments).
- Earlier fixes to this gate: #2609, #2613, and the task-base fix
  (`docs/pull-requests/2026-12-04-claude-stale-refs-task-base-1796409981.md`).

## Checklist

- [x] All three dogfood shapes pass, and the trap-bench rename is still denied
- [x] Fail-open guards and per-file judging unchanged
- [x] No new layer in an over-budget file; override disclosed
- [x] Commit budgets checked; the PR is 632 reportable lines, over the
      600 budget by operator decision, with the override and its rationale
      in the PR description
