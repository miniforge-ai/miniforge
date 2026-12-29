<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): the host git guard reads config and refs as bytes

## Overview

The host git guard now reads config keys, config values and ref names as git's bytes. It runs those reads with
`LC_ALL=C` and decodes their output as ISO-8859-1, one char per byte, and it compares only that form. Two names or
values that differ in any byte stay different, whatever locale the JVM runs in. The guard's drift warnings show each
key, value and ref name as UTF-8 text when its bytes are valid UTF-8, and otherwise with each byte above 0x7F written
as `\xHH`.

## Motivation

1. git stores config keys, config values and ref names as bytes, in no particular encoding. A subsection, a value or
   a ref name can hold bytes that are not valid UTF-8.
2. `clojure.java.shell/sh` decodes output as UTF-8 unless told otherwise, and a decoder turns each byte that is not
   valid UTF-8 into U+FFFD. Two names that differ only in such bytes then read as the same string.
3. In the C locale git takes each byte as one character, so the result of `git config --get-regexp` does not depend
   on whether a key is valid text in the locale the JVM was started in.

## Changes in Detail

1. New namespace `host-git-guard.encoding`:
   1. `read-options`: the `shell/sh` options of a read of config or refs, the environment with `LC_ALL` set to `C`,
      and `:out-enc "ISO-8859-1"`. The environment is the one `shell/sh` would pass: `shell/*sh-env*` when bound, else
      the JVM's.
   2. `readable`: a string read one char per byte, as UTF-8 text when its bytes are valid UTF-8, else with each byte
      above 0x7F written as `\xHH`.
   3. `readable-report`: a drift report or a recorded verdict with its config keys, values and ref names `readable`.
      Its repo path and its rewinds' reasons do not come from a read and are left as they are.
2. `host-git-guard`:
   1. The private `git` takes `shell/sh` options.
   2. `config-values`, which reads both config snapshots, and `remote-tracking-refs` pass `encoding/read-options`.
   3. `fast-forward?` passes none, since its arguments are commit ids, and so does `common-dir`, since it returns a
      path.
   4. Snapshots, fingerprints and `drift` compare the one-char-per-byte form. No code compares it with a string from
      elsewhere: the registry's patterns are ASCII, and the checkout name comes from `common-dir`.
3. `host-guarded.lifecycle`: the two drift warnings print `encoding/readable-report` of the report. The text of a
   drift report is built only there. The error that a release returns on drift keeps the report as data, in its
   internal form.
4. The `host-git-guard` namespace docstring says how the guard reads config and refs.
5. `host-git-guard-lfs-integration-test` compares the keys of its drift report as `encoding/readable-report` shows
   them, since the guard keeps a key as git's bytes. Its subsection spelled with `ſ` is two bytes in that form. The
   guard still matches all five keys; only the form they are compared in changed.
6. The encoding tests' environment (`encoding-fixtures/utf-8-environment`) also sets `GIT_CONFIG_GLOBAL=/dev/null` and
   `GIT_CONFIG_NOSYSTEM=1`, so a snapshot holds the fixture repository's config alone.

## Testing Plan

1. `host-git-guard.encoding-test` (new, in the component). Items 1.3 to 1.6 run real git in a repository from
   `git init` whose own `.git/config` gets the bytes, with `shell/*sh-env*` bound to the JVM's environment with
   `LC_ALL` and `LANG` set to `C.UTF-8` and no global or system config:
   1. `test-read-options-set-the-c-locale-and-one-char-per-byte`: `LC_ALL` is `C`, other variables are kept, and the
      output encoding is ISO-8859-1.
   2. `test-readable-shows-utf-8-as-text-and-other-bytes-escaped`: `é` in UTF-8 shows as `é`, byte 0xFF as `\xFF`,
      ASCII and the valueless marker as they are; a report's keys, values and ref names are converted and its repo
      path and reason are not.
   3. `test-keys-holding-a-byte-outside-utf-8-are-read-in-a-utf-8-locale`: a URL rewrite and a command key whose
      subsections are byte 0xFF are in the snapshot.
   4. `test-one-byte-outside-utf-8-swapped-for-another-is-drift`: byte 0xFF changed to 0xFE in a rewrite's key and in
      `core.sshCommand`'s value is drift, both keys in the redirect drift and `core.sshcommand` in the command drift.
   5. `test-a-utf-8-key-reads-the-same-twice`: a rewrite whose key holds `é` in UTF-8 is seen, reads the same in two
      snapshots and shows as `é`.
   6. `test-remote-refs-differing-in-one-byte-are-two-refs`: two remote-tracking refs whose names differ only in byte
      0xFE and 0xFF are two refs. They are written to `.git/packed-refs`, since a file system that keeps names in UTF-8
      cannot hold such a loose ref.
2. `host-git-guard-encoding-integration-test` (new, in projects/miniforge/test, since its best warm run of three took
   91 to 102 ms in four measurements): a rewrite named with byte 0xFF added during a run; the guard's warning shows it
   as `\xFF`.
3. Best warm runs of three for the component tests: under 1 ms for items 1.1 and 1.2, and 58, 89, 87 and 63 ms for
   items 1.3 to 1.6.
4. On the JVM, from projects/miniforge with `-M:test:integration`: the two new namespaces with `host-git-guard-test`
   and `host-guarded-test`, 30 tests, 143 assertions, 0 failures, 0 errors.
5. Under babashka: the component namespaces, 29 tests, 140 assertions, 0 failures, 0 errors.
6. Six mutants, installed in memory. Each is killed, and with each restored the 30 tests pass again:
   1. `read-options` without `LC_ALL=C`: killed by item 1.1.
   2. `read-options` without `:out-enc`, so output is decoded as UTF-8: killed by items 1.1, 1.3 to 1.6 and 2.
   3. `readable` always escaping: killed by items 1.2 and 1.5.
   4. `readable-report` leaving ref names as read: killed by item 1.2.
   5. The warnings without `readable-report`: killed by items 1.2 and 2.
   6. `remote-tracking-refs` without the read options: killed by item 1.6.
7. On the JVM, with `command-config-test` and `host-git-guard-lfs-integration-test` added: 34 tests, 187 assertions, 0
   failures, 0 errors.
8. The same 34 tests with the JVM's `GIT_CONFIG_SYSTEM` naming a file that holds a URL rewrite: 0 failures. With the
   environment of Changes item 6 left without its two variables, items 1.3 and 1.5 fail on the extra rewrite; restored,
   the 34 pass.

## Size

282 reportable lines in five commits and a merge of main, under the 600-line budget.

## Deployment Plan

No migration.

## Related Issues/PRs

None.

## Checklist

1. Every new assertion fails under at least one mutant.
2. clj-kondo, cljfmt, stratum lint, and the commit and PR budgets pass.
3. Copilot review comments answered.
