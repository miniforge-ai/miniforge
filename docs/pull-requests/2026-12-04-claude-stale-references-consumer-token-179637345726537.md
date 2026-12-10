<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references lists only files that reference the token whole

## Overview

The stale-references gate found a removed token's consumers by substring.
A removed `:ledger/skip` failed the gate on a file that uses only
`:ledger/skipped`, and a removed `read-ledger` failed it on an importer
that calls only `p/read-ledger-fast`. The gate now lists a file only when
one of its lines references the token as a whole token. A def'd name
still counts when an alias qualifies it, as in `p/read-ledger`.

## Motivation

`referencing-files` runs `git grep -F`, a substring search, and
`check-stale-references` listed every in-scope file it returned.
`first-hit` reported the first line containing the substring as the
evidence. A false listing fails the implement gate, and the repair loop
sends the implementer to change a file that does not use the removed
token.

`token-present?` is the whole-token reading that `removed-tokens` uses,
and since #2609 `content-tokens` too. It cannot judge consumers on its
own: `/` is a token constituent, so it does not count `p/read-ledger` as
a reference to `read-ledger`.

## Changes in Detail

1. `token-referenced?` (new, public for tests): whether a line refers to
   a token. It applies `token-present?`. For a def'd name it first drops
   each `alias-qualifier`, a `p/` after a reader boundary (line start,
   whitespace, comma, delimiter, terminating macro or comment), optionally
   through a quote or var quote, so `(p/read-ledger)`, `#'p/read-ledger`
   and `[identity,p/read-ledger]` count. The qualifier is any run of
   characters the reader keeps in a symbol, so `p$/` and `p'/` qualify
   too. `'` and `#` count as a prefix only at a token's start, where the
   reader reads them as macros. A keyword's namespace is not a qualifier,
   so `:ledger/read-ledger` and `:ledger'v2/read-ledger` do not count, and
   neither does the def name
   used as a qualifier, `read-ledger/other`. For a keyword token, `/`
   stays part of the keyword, so `:ledger/skipped` is not a reference to
   `:ledger/skip`.
2. `grep-hit` (new): parses one `git grep -n -z` line,
   `path NUL lineno NUL text`, into `{:file :line :text}`.
3. `first-hit` returns the first line of the file that references the
   token, or nil when none does. It moves to Layer 2 because it now calls
   `token-referenced?`.
4. Both `git grep` calls print file names as on disk (`-z`), and
   `first-hit` passes its path with `--literal-pathspecs`. Before, `-l`
   printed a name git quotes, such as `tasks/café.clj`, as
   `"tasks/caf\303\251.clj"`, and a pathspec of that string matches
   nothing. With every listed file now needing a hit, that quoting would
   have dropped the consumer and passed the gate.
5. `check-stale-references` builds `hits` from the in-scope candidates
   whose `first-hit` is non-nil, up to `max-files-per-token`, and `files`
   from those hits. Before, `files` was the first `max-files-per-token`
   candidates, and a file with no hit could be listed without evidence.
   Now each listed file has a hit.
6. The namespace docstring states that a stale reference is a whole-token
   reference.

Cost: `first-hit` runs one `git grep` per in-scope candidate until
`max-files-per-token` files have a hit. Before, it ran at most
`max-files-per-token` times per token. A token whose candidates are all
longer tokens now costs one `git grep` per candidate. For a bare token the
candidates are the family's importers; a namespaced keyword is searched
repo-wide.

Not changed: `import-needles` finds a family's importers by substring
too, so `[ai.miniforge.codex-gap` also matches a require of
`ai.miniforge.codex-gap-extra`. That widens the consumer set and does not
by itself list a file, because the file must still reference the token.

## Testing Plan

1. `token-referenced?-reads-whole-tokens-and-aliases`: `p/read-ledger`,
   `#'p/read-ledger`, `[identity,p/read-ledger]`,
   `[(identity)p/read-ledger]`, `p$/read-ledger`, `p'/read-ledger`,
   `ledger.v2&x/read-ledger`, `'p/read-ledger`, `ledger'v2/read-ledger` and
   `ledger#v2/read-ledger` reference `read-ledger`; `p/read-ledger-fast`,
   `:ledger/read-ledger`, `:ledger'v2/read-ledger`,
   `:ledger#v2/read-ledger` and `read-ledger/other` do not;
   `:ledger/skipped` does not reference `:ledger/skip`; `:ledger/skip`
   does.
2. `check-ignores-consumers-of-a-longer-keyword`: removing
   `:ledger/skip` lists only the file that uses `:ledger/skip`, not the
   one that uses `:ledger/skipped`. It fails on main.
3. `check-lists-alias-references-to-a-removed-def`: removing
   `read-ledger` lists only the importer that calls `p/read-ledger`, and
   its hit is line 3, not the earlier `p/read-ledger-fast` line. It fails
   on main (two assertions).
4. `check-lists-a-consumer-git-would-quote`: a consumer named
   `tasks/café.clj` is listed under that name, with its hit on line 2. It
   fails on main, which lists the quoted name with no hit, and on
   `65feee2`, which passes the gate.
5. Ran all 26 gate test namespaces on the JVM with `LANG=C.UTF-8`: 259
   tests, 960 assertions, 0 failures.

## Deployment Plan

No migration. The gate now passes changes it refused before: those whose
only listed consumers used a longer token. A consumer that references
the removed token is listed as before.

## Related Issues/PRs

1. Follows #2609, which made `removed-tokens` read whole tokens. Its PR
   doc named this consumer search as left for its own change.
2. Found by the Linux dogfood loop.

## Notes

1. `stale_references.clj` spans 6 layers on main (SL003). The commit
   uses `MINIFORGE_STRATUM_BUDGET_MODE=warn` and adds no layer.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
- [ ] Copilot threads answered and resolved, CI green
- [ ] Merged

🤖 Generated with [Claude Code](https://claude.com/claude-code)
