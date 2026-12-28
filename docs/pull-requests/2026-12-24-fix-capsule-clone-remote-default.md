<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): a capsule with no branch named clones the remote's default

## Overview

`capsule-git/bootstrap-workspace!` cloned `(get env-config :branch "main")`
into a governed run's capsule. With no `:branch`, it now clones with no
`--branch`, so the remote's HEAD decides, and reads the branch the clone
checked out back as the result's `:base-branch`
(`git for-each-ref --format=%(if)%(HEAD)%(then)%(refname:lstrip=2)%(end) refs/heads/`,
which prints the checked-out branch's exact name, and nothing when no
branch is checked out). A run that names a branch clones it as before.

If the lookup succeeds and finds no branch checked out, the bootstrap
fails with `:capsule-default-branch-unresolved` and the catalog text
`:oci/default-branch-unresolved`, which names no address. That
happens when the remote's HEAD is detached at a commit no branch points
to, names a branch the remote does not have, or the remote is empty.
The text says to name a branch, or to push a first commit to an empty
repository. A lookup that fails,
such as when the container stops after cloning, is returned as it is.
As with any failed bootstrap, the container is removed.

Neither default-branch error names the repository's address, in its
text or in data. No parse of a URL can know how git's config, such as
an `insteadOf` rewrite, or a remote helper will read it, so none can
tell which part of it holds a credential. The run records its
repository already. Earlier commits in this PR named the address
through a parser, `repo-name`. The second to eighth reviews each found
another address git reads differently from it, so the eighth review's
change removes it.

The lookup's output is split on newlines and only empty lines are
dropped. Trimming it also dropped non-ASCII whitespace, which git
allows at the end of a branch name.

The runtime CLI's output is decoded as UTF-8, so a default branch whose
name is not valid UTF-8 comes back with U+FFFD in place of its invalid
bytes, a name the clone does not have. A looked-up name holding U+FFFD
fails the bootstrap with `:capsule-default-branch-not-utf8` and the
catalog text `:oci/default-branch-not-utf8`, which names no address
and no part of the branch name. A valid name that holds U+FFFD itself
reads the same, so the text gives both causes and a way out for each:
name that branch in the run, or rename it on the remote or name
another.

With merge parents (#3361), the lookup runs before the merge, and
`merge-parents!` merges into the branch it found. With no branch named,
the first parent must be the remote's default.

## Motivation

A governed run of a repository whose default branch is not "main"
cloned "main" into its capsule. It failed when the remote has no
"main", and cloned the wrong branch when it has one. The workflow PR
`fix/run-default-branch` resolves the default before acquisition and
passes it as `:branch`. It cannot when the run's `:repo-path` is not a
git repository, so the literal was still reached there. This PR removes
the literal instead of guessing a name.

The capsule clones every branch, so asking the clone which branch it
checked out costs one local git command and no network.

## Changes in Detail

| File | Change |
|------|--------|
| `oci_cli/capsule_git.clj` | `clone-command`: `--branch` only when a branch is named. `checked-out-branch-command`: the `for-each-ref` lookup. `cloned-base-branch`: the named branch, else the lookup's error unchanged, else the not-UTF-8 error for a name holding U+FFFD (`decode-replacement`), else the branch the clone checked out, else the typed error. `bootstrap-workspace!` uses them, no longer defaults to "main", and merges a task's parents into the looked-up branch. |
| `runtime/messages/en-US.edn` | `:oci/default-branch-unresolved` and `:oci/default-branch-not-utf8`. |
| `capsule_clone_default_branch_test.clj` (new) | Six tests of the functions. |
| `capsule_merge_test.clj` | The bootstrap fake answers the branch lookup; a test of a no-branch bootstrap with parents. |
| `oci_cli_test.clj` | `bootstrap-workspace-returns-the-url-it-cloned-test`'s stubbed runtime answers `for-each-ref` with "main", since its clone names no branch. New `test-a-default-branch-error-names-no-address`. |
| `projects/miniforge/test/.../capsule_clone_default_branch_integration_test.clj` (new) | Six tests against real repositories, with git run from an environment without `GIT_*` variables and with no global or system config. |

What a remote's HEAD does to a clone with no `--branch`, checked with
git 2.54:

1. HEAD on a branch, such as `develop`: the clone is on `develop`, and
   `:base-branch` is "develop".
2. HEAD detached at a commit that is a branch's tip: git checks out
   that branch, so the clone is on it, and `:base-branch` names it.
3. HEAD detached at a commit no branch points to: the clone is detached
   at that commit, the lookup prints nothing, and the bootstrap fails
   with the typed error.
4. HEAD naming a branch the remote does not have: the clone's HEAD is
   unborn, the lookup prints nothing, and the bootstrap fails with the
   typed error. `symbolic-ref` printed the missing name, and reading its
   sha then failed with a generic error.
5. A tag with the default branch's name: the lookup prints the branch's
   name. `symbolic-ref --short` printed `heads/develop` for this.
6. An empty remote: `git clone` succeeds with a warning, the clone's
   HEAD is unborn, the lookup prints nothing, and the bootstrap fails
   with the typed error. `git clone --branch main` of it fails, so the
   text also gives the step for an empty repository.
7. A branch ending in U+2003 (an em space): `check-ref-format` accepts
   it, the clone checks it out, and the lookup prints its exact bytes.
8. A default branch named `caf` followed by the byte 0xE9, which is not
   UTF-8, in a reftable repository: the clone checks it out, and the
   lookup's output decodes to `caf` and U+FFFD. `rev-parse` of that
   decoded name exits 1. Loose refs on APFS refuse the name ("Illegal
   byte sequence"), so only a reftable repository can hold it there.

### Known limits

1. A valid UTF-8 branch name that holds U+FFFD itself is refused as not
   UTF-8 too, since the decoded name cannot tell the two apart. Such a
   name is rare. Naming the branch in the run's `:branch` avoids the
   lookup, and so the refusal; the refusal's text says so.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`, and with git configured as CI's
is: no system config and no `init.defaultBranch`.

1. `capsule-clone-default-branch-test` (new): `clone-command` has
   `--branch` only for a named branch; the lookup is the `for-each-ref`
   command; `cloned-base-branch` returns the named branch, a failed
   lookup's error unchanged, the cloned branch, or, for an empty lookup,
   the typed error with the catalog text and no data, which names no
   address.
2. `capsule-clone-default-branch-integration-test` (new, under
   `projects/miniforge/test`, since it runs real git). The container is
   replaced by the host: `container/exec-in-container` runs each command
   here, and no credential is resolved.
   1. A remote on `develop` and no `:branch`: the clone is on
      `develop`, with `:base-branch` "develop" and `:base-sha` develop's
      sha. With `:branch` "feature": the clone is on `feature`.
   2. A remote whose HEAD is detached at a commit no branch points to:
      the typed error, with the catalog text.
   3. A bare remote whose HEAD is detached at develop's tip: the clone
      is on `develop`, and `:base-branch` is "develop".
   4. A remote with a tag named `develop`: `:base-branch` is "develop",
      at the branch's sha.
   5. A bare remote whose HEAD names a missing branch: the typed error,
      with no data.
   6. An empty bare remote: the typed error, with the catalog text.
   The component tests also cover `cloned-base-branch` keeping a
   branch name that ends in U+2003.
3. The OCI executor's existing tests that call `bootstrap-workspace!`:
   `oci-cli-fake-runtime-test`, `oci-cli-test`,
   `oci-cli-security-gate-test` and `session-mount-test`.
4. Mutants, each a replaced function that must be caught:
   `clone-command` cloning "main" when no branch is named,
   `cloned-base-branch` returning "main" when none is named, and
   `cloned-base-branch` accepting a detached clone as "HEAD". A source mutant restores
   `(get env-config :branch "main")`. For the review fixes:
   `cloned-base-branch` turning a failed lookup into the typed error,
   and the lookup going back to `symbolic-ref --quiet --short HEAD`.
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the namespaces of items 1 to 3, 123 tests and 532 assertions,
0 failures, 0 errors. The first run had 6 failures, both from test
fixtures, which are fixed. `bootstrap-workspace-returns-the-url-it-cloned-test`
stubbed every git command's output as empty, so its clone, made with
no branch, had no base branch; the stub then answered `symbolic-ref`, now the `for-each-ref` lookup, with
"main". The detached-HEAD case detached the remote at `develop~1`,
which is `feature`'s tip, so the clone checked out `feature`; it now
commits on the detached HEAD first, so no branch points to it. All
three mutants were caught (7 failed assertions and 2 errors, 9, and 6),
and the source mutant failed 6 assertions with 2 errors. The new
component tests take under 1 ms and the three integration tests 547 to
771 ms.

After `repo-name` was added, the same namespaces ran 124 tests and 549
assertions, 0 failures, 0 errors. The four var mutants, `repo-name`
returning the URL included, were caught (7 failures and 2 errors, 21,
18 and 14), and the source mutant failed 6 assertions with 2 errors.
The integration tests took 371 to 586 ms.

After the review fixes, only the namespaces the fixes touch ran:
`capsule-clone-default-branch-test`, `oci-cli-test` and
`capsule-clone-default-branch-integration-test`, 85 tests and 299
assertions, 0 failures, 0 errors. The other namespaces of item 3 do
not stub the branch lookup and were not rerun; CI runs them. Both new mutants were caught:
a swallowed lookup error, 1 failed assertion; `symbolic-ref` back, 6.
The component tests take under 1 ms and the five integration tests 301
to 580 ms.

After the second review's fixes, the namespaces they touch,
`capsule-clone-default-branch-test`, `oci-cli-test` and
`capsule-clone-default-branch-integration-test`: 88 tests and 308
assertions, 0 failures, 0 errors. Each new mutant was caught: a helper
address shown as it is, 2 failed and 0 erred; the trim back, 1 failed
and 0 erred; an scp-like path cut at `?`, 1 failed and 0 erred; a local
path cut at `@` and `?`, 2 failed and 0 erred. The component tests take
0 ms or less and the six integration tests 117 to 390 ms. clj-kondo: 0
errors, 0 warnings. `bb lint:stratum-files`: clean.

### Review fixes

The second to seventh review sections below describe `repo-name`, which
the eighth review's change removes; they are kept as the record.

Copilot's review of f04ed25ee:

1. Thread 5055987188: a failed lookup became the "name a branch" error.
   `cloned-base-branch` now returns a failed lookup as it is, and the
   typed error only for a lookup that succeeds with no branch.
2. Thread 5055987204: `symbolic-ref --short` printed `heads/develop`
   when a tag shares the name, and the name of a missing branch when the
   remote's HEAD names one. The lookup is now the `for-each-ref` command
   Copilot gave, checked with git 2.54 in both cases, which the
   integration tests cover.
3. Thread 5055987223: the integration tests ran git with the caller's
   environment. A fixture binds `shell/with-sh-env` to the process
   environment without `GIT_*` variables, with `GIT_CONFIG_GLOBAL`
   `/dev/null` and `GIT_CONFIG_NOSYSTEM` 1, for fixture setup and for
   the host adapter.

### Second review's fixes

Copilot's review of 11ce0d19dd:

1. Thread 5056258971: a remote-helper address wrapping a URL with a
   password showed the password in the error and its `:repo`.
   `repo-name` now shows a helper's transport and its URL's host and
   path, or withholds an opaque address. Local and scp-like paths keep
   literal `@`, `?` and `#`, and an scp-like address loses only its
   user part.
2. Thread 5056258996: an empty remote reached the error, whose step,
   naming a branch, does not work for it. The text now also says to
   push a first commit to an empty repository.
3. Thread 5056259014: `str/trim` dropped U+2003 and other non-ASCII
   whitespace that git allows in a branch name, so `:base-branch` could
   name another branch. Only empty lines are dropped now.

### Third review's fixes

Copilot's review of b34e7f372f:

1. Thread 5056999172: a line separator in an address made `repo-name`'s
   patterns miss it, and the address then reached the error whole, with
   its password or token. The helper, scheme, helper-URL and scp
   patterns now match across line separators (`(?s)`).
2. Thread 5056999194: the scp pattern's optional user part was greedy,
   so `git@h:repo@v2:archive.git` showed as `v2:archive.git`. A user
   part with no `:` or `@` is now matched first, and the path keeps its
   `@` and `:`. An address with a password, which may hold `@`, still
   drops everything up to the last `@` before its first `/`.

Tests: `test-local-and-scp-paths-keep-their-literal-characters` adds
`git@h:repo@v2:archive.git` and a password holding `@`.
`test-an-address-with-a-line-separator-is-still-redacted` (new) runs a
URL, a helper URL, an opaque helper and an scp address, each with a
newline, a carriage return or U+2028, and checks the redaction and that
no planted secret shows. `capsule-clone-default-branch-test`, its
integration test, `oci-cli-test`, `oci-cli-security-gate-test` and
`session-mount-test` ran 123 tests with 525 assertions, 0 failures and
0 errors; the redaction tests take under 1 ms. The five mutants were
caught: the helper pattern on one line, 4 failures; the scheme pattern,
6; the helper-URL check, 1; the scp fallback, 2; no strict scp match, 1.
clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
changes no file.

### Main merge and the not-UTF-8 refusal

Merging main f1f06d68fb conflicted in `bootstrap-workspace!`. The merge
keeps this PR's `clone-command`, and main's cond, which returns
git-auth's `:git-token-invalid` refusal before any command runs. The
merge ran `capsule-clone-default-branch-test`, its integration test,
`oci-cli-fake-runtime-test`, `oci-cli-test`, `oci-cli-security-gate-test`
and `session-mount-test`: 137 tests with 587 assertions, 0 failures and
0 errors. A mutant that drops the refused-token clause was caught with
2 failures.

`test-a-default-branch-name-that-is-not-utf-8-is-refused` (new) stubs
the lookup's stdout as `caf`, U+FFFD and a newline. That is what the
runtime CLI's decode gives for the reftable case above. CI's git version
is not pinned, so the test does not build a reftable repository. The
error names the repository and holds no part of the name. A named branch
holding U+FFFD is the base, since it is not looked up.
With the refusal, the same six namespaces ran 138 tests with 590
assertions, 0 failures and 0 errors; the new test takes under 1 ms. A
mutant without the refusal was caught with 2 failures, both in the new
test. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes
and changes no file.

### Fourth review's fixes, and the merge parents

Merging main e75f7670fd, which has #3361, conflicted in
`bootstrap-workspace!`'s result. The merge keeps this PR's looked-up
`:base-branch` and #3361's `:merged-parents` and its refusal of parents
with no repository. The next commit passes `merge-parents!` the
looked-up branch in place of the run's `:branch`, which is nil when the
run names none.

1. Merge parents: `test-a-bootstrap-naming-no-branch-merges-into-the-remote-s-default`
   (new) runs a no-branch bootstrap of a remote whose default is
   `develop`. With `develop` as the first parent the merge runs into it,
   and with another first parent the refusal names `develop` as the
   checked-out branch and no merge runs. The bootstrap fake in
   `capsule-merge-test` answers the branch lookup, `main` unless a test
   says otherwise, so #3361's `test-bootstrap-merges-into-its-default-branch`
   keeps its meaning.
2. Thread 5058813715: `repo-name` showed `h:repo@v2:archive.git` as
   `v2:archive.git`. `scp-split` now splits as git does, at the first
   `:` after the IPv6 brackets git allows, and `scp-name` withholds an
   address with no user and an `@` before its path's first `/`. Such an
   address, and `user:pw@h:o/r.git`, which earlier showed as `h:o/r.git`,
   are now withheld. `:oci/helper-address-withheld` is renamed
   `:oci/address-withheld`, since both cases use it. With the two
   helpers, capsule_git.clj would use four layers (SL003), so
   `repo-name` and its helpers move to a new namespace,
   `oci-cli.repo-address`.
   `test-an-scp-address-is-split-where-git-splits-it` (new) covers no
   user, the withheld spellings, and IPv6 brackets with and without a
   password.
3. Thread 5058813742: the not-UTF-8 text gives both causes and both ways
   out. `test-the-not-utf-8-refusal-gives-a-way-out-for-each-cause`
   (new) checks the text names U+FFFD, naming the branch, and renaming
   it on the remote.

Results: `capsule-clone-default-branch-integration-test` (6 tests,
real git), `capsule-clone-default-branch-test` (11),
`capsule-merge-test` (15), `oci-cli-test` (80),
`oci-cli-fake-runtime-test` (9), `oci-cli-security-gate-test` (37),
`session-mount-test` (7), `kubernetes-job-creation-test` (12) and
`environment-deadline-integration-test` (24): 201 tests, 1041
assertions, 0 failures, 0 errors. The new tests take under 2 ms. The
mutants were caught: merging into the run's `:branch`, 5 failures;
no withholding, 5; no bracket handling, 1; the old text, 3.

### Fifth review's fixes

Copilot's review of 038fd43215:

1. Thread 5061914488: git's HTTP transport reads `https:///` as
   `https://`, so `https:///user:pw@h/o/r.git` kept its userinfo: the
   third slash stopped the userinfo pattern. `url-name` (new) drops a
   slash before the authority with the userinfo for every scheme but
   `file`, whose `file:///` path keeps its own.
   `test-a-third-slash-does-not-keep-the-userinfo` (new) covers
   `https:///`, `HTTPS:///` and `ssh:///` with a password, and
   `file:///` paths holding an `@` in their first part or later.
2. Thread 5061914517: git decodes percent escapes in an ssh:// URL
   before it reads the user, so `ssh://bob:pw%40h/o/r.git` has the user
   `bob:pw`. An authority that still holds `%40` after the userinfo is
   dropped is now withheld.
   `test-an-encoded-at-in-the-authority-withholds-the-address` (new)
   covers `%40` in the authority, and `%40` before a literal `@` or in
   the path, which are shown as before.
3. Thread 5061914552: a control character or a line separator in an
   address split the error or could move the terminal's cursor.
   `repo-name` now writes each control character and U+2028 or U+2029
   as its `\uXXXX` escape (`single-line`), after redaction; the
   redaction is `shown-name`, the former body of `repo-name`.
   `test-an-address-with-a-line-separator-is-redacted-and-shown-on-one-line`,
   renamed from `test-an-address-with-a-line-separator-is-still-redacted`,
   expects the escapes and adds an escape character in a local path.

Results: `oci-cli-test` 80, `oci-cli-security-gate-test` 37,
`interface-test` 33, `workspace-test` 27,
`environment-deadline-integration-test` 24, `capsule-merge-test` 15,
`capsule-clone-default-branch-test` 13, `kubernetes-job-creation-test`
12, `oci-cli-fake-runtime-test` 9, `session-mount-test` 7 and
`capsule-clone-default-branch-integration-test` 6: 263 tests, 1271
assertions, 0 failures, 0 errors. The three new or renamed tests take
under 1 ms each. Mutants, each caught and restored: the third slash
kept (3 failures); `file` read as the other schemes, which first
survived and is caught since a `file:///` case with an `@` in the
path's first part was added (1); `%40` shown (3); `%40` looked for in
the path too (1); the address left on several lines (10).
`capsule-clone-default-branch-test` alone after that case: 13 tests, 67
assertions, 0 failures.

### The authority before the query and fragment

`url-name` now reads the authority from the whole part after
`<scheme>://`, up to its first `/`, before any query or fragment is cut;
`shown-name` matches the scheme on the whole address. The userinfo runs
through the authority's last `@`. A `?` or `#` before that `@` is read
differently by different parsers (git's ssh parser takes neither as a
mark), so the address is withheld. Otherwise the userinfo is dropped,
then the query and fragment are cut. The `%40` check reads the host,
the authority after its userinfo.

`test-a-query-or-fragment-mark-before-the-userinfo-withholds-the-address`
(new) covers `ssh://bob:pw#x@h/o/r.git`, `https://bob:pw?x@h/o/r.git`
and the `ssh:///` form, all withheld, and `https://h/o/r.git?x=@y` and a
fragment holding an `@`, shown as `h/o/r.git`.

Results: the same 11 namespaces, 264 tests, 1277 assertions, 0
failures, 0 errors; `capsule-clone-default-branch-test` now has 14, and
the new test takes under 1 ms. Mutants, each caught and restored: the
scheme matched on the address cut at its first `?` or `#`, as before
this change (3 failures); a mark before the last `@` shown (3); the
query and fragment kept (6); the third slash kept (3); `file` read as
the other schemes (1); `%40` shown (3); `%40` looked for in the whole
address (2); the address left on several lines (10).

### Sixth review's fixes, and `%40` before a query or fragment mark

1. Thread 5062385778, a `?` or `#` before the userinfo's `@` in an
   ssh:// URL: the commit above reads the authority before any cut and
   withholds such an address.
2. `url-name` looks for `%40` in the authority after its last literal
   `@`, or in the whole authority when it has none, before any query or
   fragment is cut. `ssh://bob:pw#x%40h/o/r.git` and its `?` form are
   withheld; `https://h/o/r.git?x=%40`, with the `%40` after the first
   `/`, still shows `h/o/r.git`. An address with no path whose query
   holds `%40` is withheld.
3. Thread 5062385794, helper addresses and other schemes: git passes a
   remote helper's address to the helper as it is, and hands a URL of a
   scheme it does not know to a helper named for that scheme. A helper
   address now shows its transport and `<address withheld>`. A URL shows
   its host and path only for a scheme in `url-schemes`, git's own
   transports (http, https, ftp, ftps, ssh, git+ssh, ssh+git, git and
   file), in any case; with another scheme it shows the scheme and
   `<address withheld>`. The scheme pattern takes a leading digit, as
   git's does.

Tests: `test-a-remote-helper-s-address-is-withheld` (renamed from
`test-a-remote-helper-address-is-shown-without-its-credential`) covers a
helper wrapping a URL with a password, one wrapping a URL with a token
in its path, and an opaque address. `test-a-url-of-another-scheme-shows-only-its-scheme`
(new) covers `foo://` and `1foo://`, withheld, and `git+ssh`, `ssh+git`,
`FTPS` and `git`, shown as host and path. The encoded-`@` test gains the
two `%40` addresses and the query case. The line-separator test's
U+2028 case uses an https URL, since a helper's address is now withheld
whole.

Results: the same 11 namespaces, 265 tests, 1287 assertions, 0
failures, 0 errors; `capsule-clone-default-branch-test` now has 15, each
under 1 ms. Mutants, each caught and restored: the scheme matched on the
address cut at its first `?` or `#` (5 failures); a mark before the
last `@` shown (3); the query and fragment kept (6); the third slash
kept (3); `file` read as the other schemes (1); `%40` shown (5); `%40`
looked for in the host cut at its first `?` or `#`, as before (2);
`%40` looked for in the whole address (3); the address left on several
lines (10); a helper's URL shown as before (2); a scheme that must start
with a letter (1); every scheme shown as host and path (2); the scheme
compared without its case folded (2).

### Seventh review's fixes

1. Thread 5062761999: with a credential, `bootstrap-workspace!` clones
   `:https-url`, which for an scp address is its `https://` form, and
   `cloned-base-branch` named the repository by the given `:repo-url`.
   It now names it by `clone-url`, so the query and fragment of that
   https URL are dropped as for any https URL.
2. Thread 5062762036: git compares a URL's scheme with its own
   transports' as written (`starts_with` in `transport_get`) and hands
   `SSH://` or `HTTPS://` to a helper named for that scheme.
   `shown-name` now looks the scheme up in `url-schemes` as written, so
   a scheme with a capital letter shows as the scheme and `<address
   withheld>`, and `url-name` reads only `file` as the file scheme.
   `git-remote` lowercases an http(s) scheme before the clone, so an
   `HTTPS://` repository is still named by its host and path in these
   errors.

Tests: `test-a-default-branch-error-names-the-url-an-authenticated-clone-used`
(new, `oci-cli-test`) bootstraps
`git@github.com:o/r.git?access_token=tok-4242#frag-4242` with a token,
with a clone that checks out no branch and one whose branch is not
UTF-8; each error's text and `:repo` give `github.com/o/r.git`, with no
`4242`. `test-a-url-of-another-scheme-shows-only-its-scheme` shows
`ftps://` in lowercase as host and path, and withholds `SSH://`,
`HTTPS://`, `Ftps://` and `File:///`. The third-slash test drops its
`HTTPS:///` case.
`test-git-hands-a-capitalized-ssh-scheme-to-a-helper-whose-address-is-withheld`
(new, project test) runs `git ls-remote` with a `git-remote-SSH` that
records its arguments on PATH and a `GIT_SSH_COMMAND` that records
its own. For `SSH://u:pw-4242@h/o/r.git`, git runs `git-remote-SSH`
with the whole URL and not ssh, and `repo-name` withholds it. For
`ssh://u@h/o/r.git`, git runs ssh and not the helper, and `repo-name`
shows `h/o/r.git`. Checked by hand with git 2.54 first.

Results: the same 11 namespaces, 267 tests, 1302 assertions, 0
failures, 0 errors: `oci-cli-test` 81, `oci-cli-security-gate-test` 37,
`interface-test` 33, `workspace-test` 27,
`environment-deadline-integration-test` 24, `capsule-merge-test` 15,
`capsule-clone-default-branch-test` 15, `kubernetes-job-creation-test`
12, `oci-cli-fake-runtime-test` 9, `session-mount-test` 7 and
`capsule-clone-default-branch-integration-test` 7. The new project test
takes 573 ms; the new unit test under 1 ms. Mutants, each caught and
restored: the 13 above, with every scheme shown as host and path (7
failures) and the scheme compared with its case folded, the case this
review found (5), each caught by the unit test and the real-git test;
and the error named by the given `:repo-url` (4).

### Eighth review: the errors name no address

Copilot's review of 27f132e218 found two more ways git reads an address
differently from `repo-name`: git's config can rewrite the clone URL or
pick a remote helper for it (thread 5063513414), and git's ssh parser
can find a bracketed host after the first `/` (5063513432). No parse of
the URL can know how git's config or a remote helper will read it, so
the default-branch errors no longer name the address.

1. `cloned-base-branch` takes the branch and the lookup's result, not
   the URL. Its two errors carry their code and catalog text and no
   `:data`. The texts say the run names no branch, and that the
   repository's HEAD is not on a branch it has, or names a branch that
   reads back with U+FFFD.
2. `repo_address.clj`, `:oci/address-withheld`, and the tests of
   `repo-name` are removed, with the real-git test of the scheme git
   hands to a helper (thread 5063513462 was on that test).

Tests: `test-a-default-branch-error-names-the-url-an-authenticated-clone-used`
is now `test-a-default-branch-error-names-no-address`: with a token and
the scp address with a query and fragment, each error has its code, no
`:data`, and no part of the address. The unit tests compare each whole
error, and the real-git tests check the text and that no `:data` is
set.

Results: the same 11 namespaces, 257 tests, 1225 assertions, 0
failures, 0 errors: `oci-cli-test` 81, `oci-cli-security-gate-test` 37,
`interface-test` 33, `workspace-test` 27,
`environment-deadline-integration-test` 24, `capsule-merge-test` 15,
`kubernetes-job-creation-test` 12, `oci-cli-fake-runtime-test` 9,
`session-mount-test` 7, `capsule-clone-default-branch-test` 6 and
`capsule-clone-default-branch-integration-test` 6. The real-git tests
take 124 to 502 ms, the others under 1 ms. Mutants, each caught and
restored: the unresolved error with `{:repo ...}` data (3 failures), the
not-UTF-8 error with it (2 failures), a clone of "main" when no branch
is named (13 failures, 2 errors), a failed lookup turned into the typed
error (1), a name holding U+FFFD accepted (4), the lookup's lines
trimmed (1), and the merge into the run's `:branch` (5).

## Deployment Plan

A run that names its branch is unchanged. A governed run that names
none now clones the remote's default rather than "main".

Merge order:

1. PR #3361 merged first (bff4de209d).
2. This PR merged main and, in `bootstrap-workspace!`, passes
   `merge-parents!` the branch the clone read back, the `:base-branch`
   the result reports, in place of #3361's `(assoc env-config :branch
   branch)`, with the tests above.
3. `fix/run-default-branch` merges after this PR: it takes a governed
   run's branch from the `:base-branch` this PR reports.

## Related Issues/PRs

1. `fix/run-default-branch`: the workflow resolves a run's default
   branch and passes it as `:branch`. Its doc lists this literal among
   the "main" defaults left.
2. `fix/worktree-base-fail-closed`: the worktree executor's base.
3. N11 §4.2: the capsule's workspace bootstrap.
4. PR #3361, merged: `bootstrap-workspace!` merges a DAG task's parents
   (`merge-parents!`). This PR passes it the branch the clone read back.

## Checklist

1. [x] Apache header on the new Clojure files.
2. [x] User-facing text in the message catalog.
3. [x] Failure returned as a typed error, not thrown.
4. [x] Real-git test under `projects/miniforge/test`.
5. [x] Results recorded above.
