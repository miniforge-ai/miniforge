<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-software-factory): bound the release's `gh auth token` lookup

## Overview

The release phase resolves the GitHub token its PR operations use
(`release-publish/resolve-github-token`). Its last fallback ran
`gh auth token` through `clojure.java.shell/sh`, which has no timeout.
A gh that stalls, on a keyring prompt or a hung credential store, held
the release phase with it, whatever the run's deadline.

The fallback chain is now `config/resolve-token :github`, the chain the
capsule's git credentials already use (`oci-cli.git-credentials`). Its
`gh auth token` lookup gives up after 10 s, kills gh's process tree, and
counts a timeout or an interrupt as no token.

The release uses only a non-blank string token. The first source that
gives a value other than nil is the one used. A value from it that is
not a non-blank string, such as `false`, a number or a blank string,
fails the release with a `:release/invalid-token` anomaly whose text
names the source and never the value, and so does a string with a NUL
or a line break. An anomaly that
`config/resolve-token` returns fails the release with that anomaly.
enter-release returns that failure before it prepares, so
`gh auth status` is never given a refused token. In both cases nothing
is pushed. No token at all goes on as before. A release that opens no
PR (`--no-pr`) resolves no token: it neither pushes nor runs gh.

The token is set for gh and the push only when origin's host is
github.com. For any other host, or an origin whose host cannot be read,
the release sets no `GH_TOKEN`, and gh authenticates as it does on its
own. `gh auth status` checks origin's host alone (`--hostname`) when the
host is known, on the host and in the sandbox. This applies to a token
from any source, the profile's `:tokens :github` and
`MINIFORGE_GIT_TOKEN` included.

## Motivation

A sweep of the blocking calls in a governed run, done for PR #3338,
found this lookup with no bound. It is a defect on main with or without
a run deadline, so it is its own PR off main rather than part of the
deadline PRs.

`config/resolve-token` returns the profile's token as the profile holds
it, so a number or a blank string in `profile.edn` reached the release
as its token. A
later config PR makes `load-profile` return an `:invalid-input` anomaly
for a profile with such a token, and `resolve-token` return that
anomaly. This PR handles both first, so neither ever reaches a header.

## Changes in Detail

| File | Change |
|------|--------|
| `release_publish.clj` | `resolve-github-token` takes the execution context's token first, as before, then `config/resolve-token :github`, using the first value other than nil. It returns a string, nil, or an anomaly: the one `resolve-token` returned, or a `:release/invalid-token` one naming the source of a token that is not a non-blank string. `build-publish-context` resolves it only when the release opens a PR. `publish-prepared` fails a release whose token is an anomaly before publishing (`token-refused`, now public), keeping the prepared output. The `clojure.java.shell` and `clojure.string` requires go. |
| `release.clj` | `enter-release` returns `token-refused`'s failure when the executor context's token is an anomaly, before it calls `prepare-release`, whose `step-check-gh-auth` would pass it to `gh auth status` as `GH_TOKEN`. |
| `config/phase/messages/en-US.edn` | `:release/invalid-token`. |
| `config/profile.clj` | `resolve-token` checks `MINIFORGE_GIT_TOKEN` before it reads the profile, so a release with the override set reads no file, as before this PR. It reads the environment through `env-value`, which a test can stand in for. |
| `profile_test.clj` | New `resolve-token-reads-no-profile-when-the-override-is-set-test`. |
| `docs/user-guide/configuration.md`, `docs/configuration.md` | The release's token order now includes the profile's `:tokens :github`, before `GH_TOKEN`. |
| `phase-software-factory/deps.edn` | Adds `ai.miniforge/config`, which the component now calls. |
| `release_publish_test.clj` | New `test-the-github-token-comes-from-the-run-else-the-config-chain`, `test-a-release-without-a-pr-resolves-no-token` and `test-a-release-uses-only-a-string-token`. |
| `release_test.clj` | New `test-a-refused-github-token-stops-the-release-before-preparing`. Its fixtures add `with-no-host-token`. |
| `release_test_support.clj` | New `with-no-host-token` fixture: `config/resolve-token` returns nil, so a test does not read this host's token chain. |
| `release_checking_commits_test.clj`, `release_committed_work_test.clj`, `release_file_scan_test.clj`, `release_resume_base_test.clj` | Use `with-no-host-token` for each test. |
| `release_executor/push_auth.clj` | New `url-host`: the lowercased host of a URL `https-url` reads, or nil, also for a host with characters a DNS name does not have. |
| `release_executor/core.clj` | New `step-scope-github-token`, first after `step-validate-inputs` in `prepare-release`: it reads origin's URL, sets `:pr-host`, and drops `:github-token` unless the host is github.com. `step-check-gh-auth` passes `:pr-host` on. |
| `release_executor/pipeline.clj` | `execute-release-phase` and `publish-release` run `core/step-scope-github-token` after `core/step-validate-inputs`. PR #3401 moved them here from `core.clj`. |
| `release_executor/publication.clj` | `publish-committed-release` runs `step-scope-github-token` too. |
| `release_executor/git.clj`, `sandbox/commands.clj` | `check-gh-auth!` takes an optional host and adds `--hostname <host>`. |
| `github_token_scope_test.clj` | New: github.com, `*.ghe.com`, GitHub Enterprise Server and hostless origins, on the host and in the sandbox; and the scope step's place in each release entry point. |

### Behaviour change

The order was: the context's token, `MINIFORGE_GIT_TOKEN`, `GH_TOKEN`,
then `gh auth token`. It is now: the context's token,
`MINIFORGE_GIT_TOKEN`, the profile's GitHub token (`:tokens :github` in
`<miniforge-home>/profile.edn`), `GH_TOKEN`, then `gh auth token`. The
profile's token is new to this lookup. The old docstring said the order
mirrored the capsule's git credentials, which use `config/resolve-token`
and so already read the profile. A user with a profile token now opens
the release's PR with the same token its push uses. A user without one
sees no change, except that a stalled gh no longer blocks the phase.

### Known limits

A profile `:tokens {:github false}` is skipped, not refused, until the
profile-token PR that follows: main's `config/resolve-token` reads the
profile entry with `or`, so a `false` there falls through to `GH_TOKEN`
and `gh auth token`. That PR makes `resolve-token` return the typed
profile error before those fallbacks.

No CLI flag or config key sets the run's `:github-token` or
`:execution/github-token`; only callers of the release functions do.
The token a user sets is the profile's `:tokens :github` or
`MINIFORGE_GIT_TOKEN`, through `config/resolve-token`, and it now
applies only to github.com origins. The two configuration docs say so.

### Review fixes

Copilot's review of 561ff68f6:

1. Thread 5055286457: this is main's `step-push`; this PR adds a token
   source, not this path. It is fixed in its own release-executor PR,
   off main.
2. Thread 5055286480: a blank profile token was used, ahead of
   `GH_TOKEN`. This PR refuses a blank token from any source with
   `:release/invalid-token`. The config PR that follows makes a blank
   profile value a typed error naming its key, and a blank
   `MINIFORGE_GIT_TOKEN` or `GH_TOKEN` count as unset, so the chain goes
   on, as gh does.
3. Thread 5055286503: `resolve-token` read the profile before checking
   `MINIFORGE_GIT_TOKEN`, so with the override set the release now read
   a file it did not read before. `resolve-token` checks the override
   first.
4. Thread 5055286525: the two configuration docs gave the old order.
   Both now include the profile's token.

Copilot's review of 72de63517:

1. Thread 5055810884: a profile `:tokens {:github false}` falls through
   to `GH_TOKEN`. That is main's `config/resolve-token`, unchanged here;
   see Known limits. The profile-token PR that follows this one fixes it.
2. Thread 5055810906: `if-let` read a `false` token as absent, so
   `:execution/opts {:github-token false}` fell through to later sources.
   `resolve-github-token` now takes the first value other than nil, and
   its check refuses `false` as it refuses a number.
3. Thread 5055810928: a refused token reached `prepare-release`, whose
   `step-check-gh-auth` would pass it to `gh auth status`. `enter-release`
   now returns the typed failure before preparing; `publish-prepared`
   keeps its check for a token resolved at publish time.
4. Thread 5055810954: a `--no-pr` release failed on a bad credential it
   never uses. `build-publish-context` resolves the token only when the
   release opens a PR; every use of the token in the release executor is
   already skipped when `:create-pr?` is false.

Copilot's review of 885780c81:

1. Thread 5056288414: reading the profile when only `GH_TOKEN` is set
   can block on a profile path that is not a regular file. The
   profile-token PR that follows, PR #3397, fixes it: `load-profile`
   refuses a path that is not a regular file and bounds the read, each
   with a typed anomaly.
2. Thread 5056288437: the token was set as `GH_TOKEN` whatever origin's
   host is. The token is now set for gh only when the PR's host is
   github.com, and `gh auth status` checks that host alone.
3. Thread 5056288459: a token with a NUL passed the check. A token with
   a NUL, a carriage return or a line feed now fails the release with
   `:release/invalid-token`, whose text describes the accepted format
   and not the value.
4. Thread 5056288475: release tests read this host's token chain, so a
   blank or numeric token there failed them before the step they check.
   Their fixtures now stub `config/resolve-token` to return nil; the
   token tests stub it themselves. Four other release test namespaces
   read it the same way, and use the same fixture.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `test-the-github-token-comes-from-the-run-else-the-config-chain`
   (new): with `config/resolve-token` stubbed, the execution opts' token
   and the context's token are used without asking it, and otherwise
   its result for `:github` is.
2. `test-a-release-uses-only-a-string-token` (new): for a release that
   opens a PR, an anomaly from `config/resolve-token` fails the release
   with that anomaly, keeping the prepared output. A number from
   `resolve-token` or from the context, a blank string from
   `resolve-token` or the execution options, or `false` from the
   execution options or the context while the chain has a string, fails
   it with `:release/invalid-token`, whose source is named and whose
   value appears nowhere in the result. Neither calls the release
   executor. A string token, or none, publishes as before.
3. `release-publish-test` and `config.profile-test`, which covers
   `gh-cli-token`'s 10 s bound, its bounded stdout read and its
   interrupt.
4. Source mutant: `resolve-github-token` falling back to `GH_TOKEN`
   alone, without the config chain. The new test must fail.
5. For the string-only check: two var mutants, `resolve-github-token`
   returning whatever token it finds, and one whose refusal text
   includes the value; and two source mutants, `publish-prepared`
   without its check for an anomaly token, and `resolve-github-token`
   accepting a blank string. Each must be caught.
6. `resolve-token-reads-no-profile-when-the-override-is-set-test` (new):
   with `MINIFORGE_GIT_TOKEN` stood in, the override is the token and
   `load-profile` is not called; without it, the profile is read once
   and its token used. A var mutant reads the profile first and must be
   caught.
7. The other release test namespaces: `release-test`,
   `release-committed-work-test`, `release-resume-base-test` and
   `release-checking-commits-test`.
8. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.
9. `test-a-release-without-a-pr-resolves-no-token` (new): with
   `:create-pr? false`, the publish context has no token and the
   resolver, stubbed to return an anomaly, is never called; the release
   completes.
10. `test-a-refused-github-token-stops-the-release-before-preparing`
    (new, `release-test`): `enter-release` with
    `:execution/opts {:github-token false}` fails with
    `:release/invalid-token` and never calls `prepare-release`.
11. Source mutants for the second review: `if-let` in place of
    `if-some` for the run's two token sources; the token resolved
    whatever `:create-pr?` is; `enter-release` without its check. Each
    must be caught.

12. `test-a-release-uses-only-a-string-token` gains rows for a NUL, a
    line feed and a carriage return, from `config/resolve-token` and
    from the execution options; the value appears nowhere in the result.
13. `github-token-scope-test` (new, five tests): a github.com origin in
    scp, https and ssh form keeps the token and checks
    `gh auth status --hostname github.com` with it; a `*.ghe.com` origin
    and a GitHub Enterprise Server origin get no token, no env and a
    check of their own host, so `GH_ENTERPRISE_TOKEN` is neither set nor
    removed; no origin, a local path, `file://`, https on another port
    and a host with a `;` get no token, no `:pr-host` and an unscoped
    check. Each runs on the host and in the sandbox. The fifth test
    runs `prepare-release`, `execute-release-phase`, `publish-release`
    and `publish-committed-release` with their steps stubbed: each
    scopes the token right after its input check, before the gh check
    or the prepared check.
14. The release-executor test namespaces, for the new step in each
    pipeline.
15. Mutants for the third review: the token kept for every host; the
    token dropped for every host; the token kept when the host cannot be
    read; `url-host` without its DNS-name check; the host check without
    `--hostname`, on the host and in the sandbox; the NUL and line-break
    check removed; `release-test` without `with-no-host-token`, run with
    a `MINIFORGE_GIT_TOKEN` holding a line feed; the scope step
    removed from each of the four entry points; and
    `release-committed-work-test` without its fixture, with that
    `MINIFORGE_GIT_TOKEN`. Each must be caught.
16. With that `MINIFORGE_GIT_TOKEN`, `release-test` and the release
    test namespaces that end in a release pass: `release-test`,
    `release-committed-work-test`, `release-resume-base-test`,
    `release-checking-commits-test`, `release-file-scan-test`,
    `artifact-persistence-test`, `phase-terminal-test` and
    `workflow.release-integration-test`.

Results: the two namespaces ran 19 tests and 39 assertions, with 0
failures and 0 errors. The new test takes under 1 ms. The source mutant
failed 2 assertions. The `gh-cli-token` tests that take 100 ms or more
are on main and unchanged.

After the review fixes (items 2, 5 and 6 as above): the two namespaces
and the four of item 7 ran 85 tests and 414 assertions, with 0
failures and 0 errors. The three var mutants were caught: any token
used, 10 failed assertions and 4 errors; the refusal naming the value,
2; the profile read before the override, 2. So were the two source
mutants: `publish-prepared` without its check, 13 failed assertions
and 4 errors; a blank token used, 6 and 2. The changed release test
takes 15 ms and the new profile test under 1 ms.

After the second review: the six release test namespaces of items 1, 2,
7, 9 and 10 ran 85 tests and 437 assertions, with 0 failures and 0
errors. The three source mutants of item 11 were caught: `if-let`, 8
failed assertions and 2 errors; the token resolved for `--no-pr`, 3;
`enter-release` without its check, 2. The new publish tests take 2 ms
or less and the new release test 80 ms. `config.profile-test` is
unchanged by this round and was not rerun.

After the third review, on PR #3401's layout: 23 release-executor test
namespaces and the six release test namespaces ran 432 tests and 1655
assertions, with 0 failures and 0 errors. With a `MINIFORGE_GIT_TOKEN`
holding a line feed, `release-test` ran 36 tests and 101 assertions, and
the item 16 namespaces 76 tests and 408 assertions, all passing. Each
mutant of item 15 was caught: the token kept for every host, 27 failed
assertions; dropped for every host, 12; kept when the host cannot be
read, 20; `url-host` without its DNS-name check, 3; the host check
without `--hostname`, 5 on the host and 5 in the sandbox; the NUL and
line-break check removed, 8 failed and 3 erred; the scope step removed
from `prepare-release`, `execute-release-phase`, `publish-release` or
`publish-committed-release`, 1 each; `release-committed-work-test`
without its fixture, 13; `release-test` without it, 38. The new tests
take 3 ms or less. clj-kondo: 0 errors, 0 warnings. `bb
lint:stratum-files` passes on the changed files, `core.clj` and
`pipeline.clj` included.

## Deployment Plan

None.

## Related Issues/PRs

1. PR #3338 (`fix/nested-run-deadline`): the deadline sweep done for it
   found the unbounded lookup.
2. `config.profile/gh-cli-token`: the bounded lookup this uses.
3. PR #3397 (`fix/profile-token-validation`): bounds the profile read
   that thread 5056288414 is about.
4. PR #3401 (`refactor/release-executor-core-split`): moves the release
   pipelines out of `core.clj`, so the file passes stratum lint and can
   take this PR's edits. This PR is based on it and merges after it.

## Checklist

- [x] Apache 2.0 header on the PR doc
- [x] User-facing text in the message catalog (`:release/invalid-token`)
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New test takes under 100 ms
