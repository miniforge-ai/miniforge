<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(config): a profile token that is not a non-blank string fails the profile

## Overview

`config.profile/validate-profile` checked that `:tokens` is a map, not
what it holds, and nothing called it. `load-profile` returned whatever
Aero read, so `resolve-token` returned a profile's token as
`profile.edn` held it: a number, or a blank string, became the token.

Now:

1. `validate-profile` checks each `:tokens` value is a non-blank string.
   Each error names the key, such as `:tokens :github`, never the value.
   Its texts come from the config catalog (`config/config/messages/system.edn`).
2. `load-profile` validates what it reads. A profile that fails returns
   an `:invalid-input` anomaly whose data has `:profile/path` and
   `:profile/errors`.
3. `resolve-token` returns that anomaly after `MINIFORGE_GIT_TOKEN` and
   before the provider fallbacks (`GH_TOKEN`, `GITLAB_TOKEN`,
   `gh auth token`), so a fallback's token never stands in for the one
   the profile got wrong. A profile passed in as `:profile` is checked
   the same way. Its docstring states the return: string, nil, or
   anomaly.
4. A blank `MINIFORGE_GIT_TOKEN`, `GH_TOKEN` or `GITLAB_TOKEN` counts
   as unset, so the chain goes on past it, as gh treats an empty
   `GH_TOKEN` (`token-env`). A blank profile token is the typed error
   of item 1.
5. `load-profile` reads the profile on another thread and waits at most
   `:read-timeout-ms`, 5000 ms, from the new `config/config/profile.edn`.
   A path that is not a regular file, such as a directory or a FIFO,
   gives an `:invalid-input` anomaly without a read. A read that does
   not finish in time gives a `:timeout` anomaly whose data has the
   bound. An interrupted caller gets an `:unavailable` anomaly, with its
   interrupt flag set again. Each names the path, from a catalog text,
   and `resolve-token` returns it as it does an invalid profile's.
   Lookups of a path while its read runs wait on that read and start no
   other (`shared-read`). `config/config/profile.edn` is checked
   against a Malli schema, `profile-settings/Settings`, when first read.

## Motivation

The callers of `resolve-token` were changed first, so none uses an
anomaly or another non-string as a token: the capsule's git credential
(PR #3379, `fix/git-token-string-only`) and the release's PR token
(PR #3368).
This PR is the source fix: an invalid profile is reported where it is
read. The read had no bound: a FIFO at the profile path, or a file
system that does not answer, held every token lookup behind it.
PR #3368 already checks `MINIFORGE_GIT_TOKEN` before the profile
is read, so a set override still wins first.

## Changes in Detail

| File | Change |
|------|--------|
| `config/profile.clj` | `validate-profile` checks each token; its errors come from the catalog. New `invalid-profile` builds the anomaly. `load-profile` and `resolve-token` return it. New `token-env` passes over a blank variable. New `read-profile-file` refuses a path that is not a regular file; `load-profile` runs it on a future, shared by the lookups made while it runs (`shared-read`), and waits at most `:read-timeout-ms`. `validate-profile` checks `:identity` and its fields with `some?`. |
| `config/profile_settings.clj` (new) | `path`, the Malli schema `Settings`, `checked`, and the `settings` delay that reads and checks `profile.edn`. A separate namespace so `profile.clj` stays within three layers. |
| `config/config/profile.edn` (new) | `{:read-timeout-ms 5000}`. |
| `config/messages.clj` (new) | The component's system-locale translator, `t`. A separate namespace so `profile.clj` stays within three layers. |
| `config/config/messages/system.edn` | Ten `:profile/...` texts. |
| `config/deps.edn` | `metosin/malli` 0.16.4, the version anomaly already brings. |
| `config/interface.clj` | The `load-profile` and `resolve-token` docstrings name the three anomaly types. |
| `profile_test.clj` | Ten new tests. |
| `profile_settings_test.clj` (new) | The schema's checks. |

### Behaviour changes

1. Any `validate-profile` error fails the profile, not only a token's:
   a `:tokens` that is not a map, an `:identity` that is not a map, or
   a `:name` or `:email` that is not a string. A bad token for one host
   fails the lookup for every host. Before, these profiles loaded, and
   only a bad token for the host asked about changed the result.
2. A blank token variable no longer stops the chain: before, a blank
   `MINIFORGE_GIT_TOKEN` was returned as the token.
3. A profile Aero cannot read still loads as nil, as on main.
4. A profile path that is not a regular file fails the lookup. Before,
   Aero tried it: a directory loaded as nil, and a FIFO blocked until a
   writer opened it.
5. A profile read still stalled at the bound fails the lookup. The read
   goes on holding its thread until the file system returns, since a
   blocked file read does not end on interrupt; the caller does not
   wait for it. A later lookup of the path waits on that read, up to its
   own bound, and starts no other, so a stall holds one thread per path.
6. `{:identity false}`, and `false` for its `:email` or `:name`, fail
   the profile. A nil or absent value stays optional.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`. The tests stub the token
variables, so the host's environment does not change them.

1. `test-validate-profile-checks-each-token` (new): a number and a blank
   string each give one error naming `:tokens :gitlab`, with the number
   nowhere in it. A non-blank string passes.
2. `test-an-invalid-profile-fails-the-load-and-the-token-lookup` (new):
   a `profile.edn` with a number token loads as the `:invalid-input`
   anomaly, with its errors and path, and the value nowhere in it.
   With no token variable set and `gh` stubbed to fail the test if it
   runs, `resolve-token` returns the anomaly for a passed-in profile
   with a bad token, for its own host or another, and the token for a
   valid one.
3. `test-a-blank-token-variable-counts-as-unset` (new): with blank
   `MINIFORGE_GIT_TOKEN`, `GH_TOKEN` and `GITLAB_TOKEN` stood in, a
   GitHub lookup gets gh's token and a GitLab one nil. A non-blank
   override is used, and the profile is not read.
4. The rest of `profile-test`.
5. Mutants, each must be caught: `validate-profile` not checking the
   tokens, `load-profile` skipping the validation, an error that
   includes the value, and `token-env` returning a blank variable. A
   source mutant has `resolve-token` go on to the fallbacks past an
   invalid profile.
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.
7. `test-the-shipped-profile-read-bound-is-positive` (new): the shipped
   `:read-timeout-ms` is a positive integer.
8. `test-a-profile-path-that-is-not-a-regular-file-is-refused` (new): a
   directory and a FIFO (from `mkfifo`) each give `:invalid-input`
   naming the path, with no read of the FIFO.
9. `test-a-profile-read-that-outlasts-its-bound-gives-a-timeout` (new):
   with the read stubbed to block and a 50 ms bound, the load gives
   `:timeout` with the path and bound in its data, in under 20 times
   the bound.
10. `test-an-interrupted-profile-read-gives-an-anomaly-and-keeps-the-flag`
    (new): a caller interrupted before the load gets `:unavailable`, and
    its interrupt flag is set afterwards.
11. Mutants, each must be caught: no regular-file check; the timeout
    typed `:unavailable`; the wait 100 times the bound; the
    `InterruptedException` catch replaced; the interrupt flag not set
    again.

Results: `profile-test` and `release-publish-test` ran 25 tests with 95
assertions, 0 failures and 0 errors. The three new tests take 1 ms or
less. The four var mutants were caught: the tokens unchecked, 11 failed
assertions; the load skipping validation, 5; the value in an error, 5
and 1 error; a blank variable kept, 2. The source mutant gave 1 error,
the stubbed `gh` failing the test. clj-kondo: 0 errors, 0 warnings.
`bb lint:stratum-files`: clean.

After the read bound: `profile-test` and `release-publish-test` ran 29
tests with 109 assertions, 0 failures and 0 errors. Of the four new
tests, the bound test takes 53 ms and the file test 13 ms; the others
take under 1 ms. The five mutants were caught: no file check, 3 failed
assertions and 1 error; the timeout's type, 1; the longer wait, 1, the
elapsed-time assertion; the catch replaced, 1 error; the flag not set
again, 1. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`
passes; its autofix moved the three tests that use the stubs into a
new layer 1, a label and position change only.

### Review fixes

Copilot's review of d22b772cd8:

1. Thread 5056738183: `{:tokens false}` skipped the map check, so the
   profile loaded and the lookup went on to the fallbacks. The check
   now uses `some?`: `false` fails as tokens that are not a map, and an
   absent or nil `:tokens` stays optional.
2. Thread 5056738200: `token-env` skipped a blank `GH_TOKEN`, but gh
   still started with it, and gh takes any non-empty `GH_TOKEN` as its
   token, so a lookup got nil in place of gh's saved token. gh now
   starts with `GH_TOKEN` and `GITHUB_TOKEN` as `env-value` reads them,
   and without either one when it is blank.

Tests: `test-a-false-tokens-value-fails-the-profile` checks the error
and that `resolve-token` returns `:invalid-input` with no fallback run.
`test-gh-starts-without-a-blank-token-variable` runs `gh-cli-token` on a
stand-in gh, one `sh` that prints a non-empty `GH_TOKEN`, else a
non-empty `GITHUB_TOKEN`, else its saved token: with both blank it gives
the saved token, and with a `GH_TOKEN` that token. `profile-test` and
`release-publish-test` ran 31 tests with 113 assertions, 0 failures and
0 errors; the two tests take 0 ms and 24 ms. The three mutants were
caught: the truthiness check back, 1 failure and 1 error; a blank
variable passed to gh, 1; gh's variables left as inherited, 1.
clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes; its
autofix moved the stand-in and the gh test up one layer, a label and
position change only.

Copilot's review of 3ae5aced93:

1. Thread 5058330654: each lookup started a new read even while an
   earlier read of the path was stuck, and a read can ignore
   `future-cancel`, so lookups during one stall each held a thread.
   `shared-read` now keeps each read, by path, until its thread ends; a
   lookup made meanwhile waits on it and starts no other. The timed-out
   lookup no longer cancels the read, since other lookups may be
   waiting on it. A lookup after the read ends reads again.
2. Thread 5058330668: the `:identity`, `:email` and `:name` guards
   tested truthiness, so `false` passed. They use `some?` now, as
   `:tokens` does.
3. Thread 5058330682: `:read-timeout-ms` was checked only for presence,
   so a nil or text bound reached the timed wait and threw there.
   `profile-settings/checked` validates `profile.edn` against the Malli
   schema `Settings` (a whole number of at least 1) when it is first
   read, and throws an ex-info whose catalog text names the file and
   the key's error, as `resource/load-config-resource` does for a
   missing key (config-as-data, dewey 007).

Tests:

1. `test-lookups-during-a-stalled-read-share-it` (new): with a read that
   goes on waiting when interrupted and a 20 ms bound, two lookups of
   one path both give `:timeout`, and one read ran.
2. `test-a-lookup-after-a-read-ends-reads-again` (new): two lookups one
   after the other read twice.
3. `test-a-false-identity-or-identity-field-fails-the-profile` (new):
   `false` for `:identity`, `:email` or `:name` gives that field's
   error; nil passes.
4. `profile-settings-test` (new): settings with a positive whole bound
   are returned. A missing bound, text, zero, a negative number and a
   fraction each throw, naming the file and `:read-timeout-ms`, with the
   catalog text.
5. `test-a-profile-read-that-outlasts-its-bound-gives-a-timeout` and
   `test-an-interrupted-profile-read-gives-an-anomaly-and-keeps-the-flag`
   keep their names. Their stand-in read now waits on a promise the test
   delivers at its end, so its thread ends without a cancel, and the
   second uses its own path. `test-the-shipped-profile-read-bound-is-positive`,
   `test-a-profile-path-that-is-not-a-regular-file-is-refused` and the
   bound test read the bound from `profile-settings/settings`. These are
   fixture changes only.
6. Mutants, each must be caught: every lookup starting its own read;
   a read never removed when its thread ends; the truthiness guards
   back; `checked` returning any settings.

`profile-test`, `profile-settings-test`, `resource-test` and
`release-publish-test` ran 44 tests with 176 assertions, 0 failures and
0 errors. The shared-read test then took 111 ms with a 50 ms bound, so
its bound went to 20 ms. `profile-test` and `profile-settings-test`
then ran 30 tests with 100 assertions, 0 failures, and that test took
56 ms. Each mutant was caught. Every lookup starting its own read: 1
failure, in `test-lookups-during-a-stalled-read-share-it`. A read never
removed: 1, in `test-a-lookup-after-a-read-ends-reads-again`. Each of
the three truthiness guards back: 1 each, in
`test-a-false-identity-or-identity-field-fails-the-profile`. `checked`
returning any settings: 24, in
`test-a-bound-that-is-not-a-positive-whole-number-is-refused`.
clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
changes no file.

## Deployment Plan

A user whose `profile.edn` fails validation gets the profile's error
where a token was resolved, instead of a token: the governed capsule's
bootstrap fails with `:git-token-invalid`, and the release fails with
the profile's anomaly. Fixing the profile, or setting
`MINIFORGE_GIT_TOKEN`, restores the lookup.

## Related Issues/PRs

1. PR #3379 (`fix/git-token-string-only`): the capsule's git credential
   uses only a string token, and refuses an anomaly as
   `:git-token-invalid`. Merge condition: this PR merges only once
   PR #3379 is on main. `resolve-token` now returns an anomaly for an
   invalid profile, and dag-executor's `resolve-git-token` passes it on
   to `git-auth`; on main without PR #3379, the capsule would put the
   anomaly into its Authorization header. Once PR #3379 is on main, main
   is merged in here with a test that an invalid profile gives
   `:git-token-invalid` on the capsule path.
2. PR #3368: the release's PR token, by the same rule. It merges first.
   Its review found the unbounded profile read; this PR bounds it.

## Checklist

1. [x] Apache header on the new Clojure file.
2. [x] User-facing text in the message catalog.
3. [x] The invalid profile, a path that is not a file, a read past its
   bound and an interrupted read are anomalies, returned, not thrown.
4. [x] The read bound is config data, not a literal in code.
5. [x] No error text includes a token's value.
6. [x] Results recorded above.
