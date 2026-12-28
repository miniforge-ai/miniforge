<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a def's metadata map is not its name

## Overview

The `:stale-references` gate finds the names a content defs with
`def-name-pattern`. Before the name, the pattern skips metadata: a bare
`^tag` or a `^{...}` map. It tried the bare form first, and `^\S+` stops
at the first blank inside a map. So in
`(def ^{:private true :stratum 0} log-message ...)` it skipped
`^{:private`, and the capture took the next word, `true`, as the def's
name. `ns-pattern` skips an `ns` form's metadata the same way and had the
same defect.

Both patterns now try a `^{...}` map before a bare `^tag`, and skip the
metadata in an atomic group, so the regex never backtracks into a map to
look for a name there. A name the capture cannot read, such as `*depth*`,
now gives no name rather than a value from the map.

## Motivation

The gate denies a change that removes a def'd name some importer still
holds. With `true` read as the name, deleting a file whose defs carry a
map such as `{:private true ...}` made `true` a removed def'd name, as did
any change that left no `true` in the changed files' code, and the gate
then searched the producer's importers for the token `true`. The real
name was not a candidate at all.

In this repository, the old pattern reads 73 defs in 38 files as `true`.
The new pattern reads 69 of them by their real names. The other 4 give no
name, since the capture does not read their names: a dynamic var
(`*wait-turn!*`), and in tests' fixture strings a one-letter name and two
dynamic vars. No other def or `ns` name changes. No `ns` form in the
repository has a map whose first value starts with a letter, so the
`ns-pattern` change guards the same case without changing a result today.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/stale_references.clj` | `def-name-pattern` and `ns-pattern` try a `^{...}` map before a bare `^tag` and skip the metadata in an atomic group. Docstrings say what is skipped. |
| `gate/stale_references_test.clj` | `content-tokens-skip-a-def-metadata-map`: a map holding `:private true` gives the def's name and not `true`, a map before a bare tag is skipped, and a dynamic var's map gives no `true`. In `removed-tokens-semantics`, deleting a def with such a map does not remove `true`. |
| `gate/stale_references_scope_test.clj` | `ns-name-of` reads the name after `^{:no-doc true}`. |

## Testing Plan

- Five of the six new assertions fail on the previous patterns and pass
  on the new ones. The sixth, a map before a bare tag, passes on both and
  guards the order the metadata is skipped in.
- `ai.miniforge.gate.stale-references-test`,
  `ai.miniforge.gate.stale-references-scope-test` and the other
  `stale-references` test namespaces pass.
- A scan of every `.clj`, `.cljc`, `.cljs`, `.bb` and `.edn` file in the
  repository compares the old and new patterns' names: only the 73 `true`
  readings change.
- clj-kondo reports nothing on the changed files, and
  `bb lint:stratum-files` leaves them unchanged.

## Edge Cases

- A metadata map holding a nested map (`^{:a {:b 1}} name`) is not
  skipped whole by `[^}]*`, so its def gives no name, as before.
- A private def's name is now a candidate. `produced/tokens` leaves out
  names a content defs only privately, so removing one is still not a
  stale reference.

## Deployment Plan

None. The change applies to the next implement round that runs the gate.

## Related Issues/PRs

- Follows #3305, which leaves privately def'd names out of the removed
  names; the second edge case above relies on it.

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] New assertions fail on the previous patterns
- [x] `bb lint:stratum-files` leaves the changed files unchanged
- [x] clj-kondo clean on changed files
- [x] `stale-references` test namespaces pass
