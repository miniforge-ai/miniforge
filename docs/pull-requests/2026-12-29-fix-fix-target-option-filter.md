<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the address check refuses a dash-led address and a partial-clone filter

## Overview

`fix-target/check`, which returns the address a fix loop git command that reaches the PR repository runs against, now
also refuses two things: an address that starts with `-`, or whose user or host does, and a listing that sets
`remote.<name>.partialclonefilter`. `check` has no caller yet; a later PR of the fix-loop stack adds one.

## Motivation

No address of the PR repository starts with `-`, or has a user or host that does, so the check refuses one. git 2.54
treats a remote with `remote.<name>.partialclonefilter` set as a partial-clone remote, with or without
`remote.<name>.promisor`; the check already refused `extensions.partialclone` and a true `remote.<name>.promisor` for
that reason.

## Changes in Detail

1. `fix-target-url/url-parts`: an https://, ssh:// or scp-like address with a host now also has a `:user`, the part of
   its authority before the `@`, as written, when it has one.
2. `fix-target/address-problem`: an address, or its user or host, that starts with `-` is refused with
   `:fix/target-option`, before any other check.
3. `fix-target/listed-refusal`: `remote.<name>.partialclonefilter`, with any value, is refused as `:partial-clone`.
4. `config/pr-lifecycle/messages/system.edn`: `:fix/target-option`.

## Testing Plan

1. `fix-target-test/test-an-address-or-its-user-or-host-that-starts-with-a-dash-is-refused` (new): url rules that give
   `--upload-pack=x@github.com:o/r`, `-oProxyCommand=x@github.com:o/r`, `ssh://-oProxyCommand=x@github.com/o/r`,
   `ssh://-github.com/o/r` and `-github.com:o/r`, each for a fetch by insteadOf and a push by pushInsteadOf, are
   refused as `:fix/target-option`; an `ssh://git@github.com/` rule gives its address; a file path `-srv/r` as the
   repository's URL, with protocol.file.allow always in global config, is refused as `:fix/target-option`.
2. `fix-target-test/test-a-partial-clone-filter-is-refused-naming-the-key` (new): the key alone, with
   `remote.origin.promisor` false, and with an empty value, each refused naming the key.
3. `fix-target-url-test/test-an-address-is-read-as-git-reads-it`: the rows with a user now expect it as `:user`.
4. Under babashka: `fix-target-test` and `fix-target-url-test`, 19 tests, 185 assertions, 0 failures, 0 errors.
5. Under babashka, 6 mutants, all killed: each of the address, user and host checks removed, the user dropped from a
   :// URL and from an scp-like address, and the filter key not refused.
6. On the JVM, `*warn-on-reflection*` on and no warning in the two namespaces' sources, six passes in one JVM: 19 tests
   and 185 assertions on the first pass, 114 tests and 1110 assertions in all, 0 failures, 0 errors. Every test's best
   warm pass was 1 ms or less, so both stay component tests.

## Size

71 reportable lines from main (24854a9e63), under the 600-line budget: 38 source, 33 test, in two commits of 54
(the dash-led address) and 17 (the partial-clone filter).

## Deployment Plan

No migration. `check` has no caller yet, so nothing that runs today changes.

## Related Issues/PRs

Part of the fix-loop stack that replaces PR #2263. Follows #3630 (`fix/pr-fix-git-target`), merged, which added
`fix-target/check`.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
