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

## Motivation

The callers of `resolve-token` were changed first, so none uses an
anomaly or another non-string as a token: the capsule's git credential
(PR #3379, `fix/git-token-string-only`) and the release's PR token
(PR #3368).
This PR is the source fix: an invalid profile is reported where it is
read. PR #3368 already checks `MINIFORGE_GIT_TOKEN` before the profile
is read, so a set override still wins first.

## Changes in Detail

| File | Change |
|------|--------|
| `config/profile.clj` | `validate-profile` checks each token; its errors come from the catalog. New `invalid-profile` builds the anomaly. `load-profile` and `resolve-token` return it. New `token-env` passes over a blank variable. |
| `config/messages.clj` (new) | The component's system-locale translator, `t`. A separate namespace so `profile.clj` stays within three layers. |
| `config/config/messages/system.edn` | Six `:profile/...` texts. |
| `config/interface.clj` | The `load-profile` and `resolve-token` docstrings state the anomaly. |
| `profile_test.clj` | Three new tests. |

### Behaviour changes

1. Any `validate-profile` error fails the profile, not only a token's:
   a `:tokens` that is not a map, an `:identity` that is not a map, or
   a `:name` or `:email` that is not a string. A bad token for one host
   fails the lookup for every host. Before, these profiles loaded, and
   only a bad token for the host asked about changed the result.
2. A blank token variable no longer stops the chain: before, a blank
   `MINIFORGE_GIT_TOKEN` was returned as the token.
3. A profile Aero cannot read still loads as nil, as on main.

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

Results: `profile-test` and `release-publish-test` ran 25 tests with 95
assertions, 0 failures and 0 errors. The three new tests take 1 ms or
less. The four var mutants were caught: the tokens unchecked, 11 failed
assertions; the load skipping validation, 5; the value in an error, 5
and 1 error; a blank variable kept, 2. The source mutant gave 1 error,
the stubbed `gh` failing the test. clj-kondo: 0 errors, 0 warnings.
`bb lint:stratum-files`: clean.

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

## Checklist

1. [x] Apache header on the new Clojure file.
2. [x] User-facing text in the message catalog.
3. [x] The invalid profile is an anomaly, returned, not thrown.
4. [x] No error text includes a token's value.
5. [ ] Results recorded above.
