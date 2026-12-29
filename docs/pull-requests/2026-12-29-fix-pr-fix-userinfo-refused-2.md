<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the address check refuses a user in an https address and any password

## Overview

The fix loop's address check (`fix-target/check`) refuses an address the config's url rules give that names a user
in an https URL, or a password in any URL. The fix loop takes https credentials from a credential helper on its
allowlist, not from the address. Part of the stack that replaces PR #2263. It branches from main and does not depend
on #3701.

## Motivation

The check judges the address git itself makes of the PR repository's URL under the url rules. Credentials for that
address come from the credential helpers the helper allowlist approves, so an address that carries a user or password
of its own is refused, and the refusal does not repeat them.

## Changes in Detail

1. `fix-target-url/url-parts`: for an https:// or ssh:// URL with a host, the userinfo before the authority's `@` is
   read as `:user`, up to its first `:`, and `:password`, what follows that `:`, empty or not. An scp-like address
   (`user@host:path`) takes no `:` in its user and gives `:user` alone. The parse is the one the check already uses:
   an authority holding a `%`, `?`, `#`, backslash, a second `@` or a character outside printable ASCII still names no
   host, so a percent-encoded `:` or `@` in a :// user is refused as naming no host. An `@` in the path is not
   userinfo.
2. `fix-target/address-problem`: after the leading `-` check, an https address with a `:user` (an empty one included)
   or any address with a `:password` (an empty one included) gives `:fix/target-userinfo`. An ssh user alone, ssh://
   or scp-like, is allowed.
3. `config/pr-lifecycle/messages/system.edn`: `:fix/target-userinfo`. The message names no part of the address, and
   the refusal's data is `{:problem :fix/target-userinfo}`.

## Testing Plan

1. `fix-target-url-test/test-an-address-is-read-as-git-reads-it`: rows for `https://u:t@…` (user and password),
   `https://@…` (empty user), `https://:@…` (empty user and password), `ssh://u:@…` (empty password),
   `ssh://u:p:q@…` (password up to the end of the userinfo) and `https://github.com/o/r@x` (an `@` in the path, no
   user).
2. `fix-target-test/test-an-address-that-names-a-user-or-password-is-refused`:
   1. url rules that give an https address with a user, a token as the user, a user and password, an empty user or
      an empty user and password, or an ssh:// address with a password, empty or not, for a fetch (insteadOf) and a
      push (pushInsteadOf): each refused as `:fix/target-userinfo`, and neither the message nor the data holds the
      user, token or password.
   2. `git@github.com:o/r`, `ssh://git@github.com/o/r`, the scp-like `u%3Ap@github.com:o/r` and the PR URL with an
      `@` in its path: allowed.
   3. An https user holding a percent-encoded `:` or `@`: refused as naming no host, the user not named.
3. `fix-target-integration-test/test-an-address-git-gives-a-user-or-password-is-refused` (miniforge project, real
   git, no network): an insteadOf that adds a user, and a pushInsteadOf that adds a user and password, to the https
   address. git's own fetch (`ls-remote --get-url`) or push (`remote get-url --push`) address holds them, it is the
   address the url rules give, the check refuses it for that direction, and its message holds neither.
4. Under bb: `fix-target-test`, `fix-target-url-test`, `fix-target-integration-test` and `fix-helpers-test`, 33
   tests, 290 assertions, 0 failures, 0 errors. clj-kondo reports 0 errors; cljfmt and stratum lint pass.
5. Mutants, 12 of 12 killed: no userinfo refusal (by the unit and the project test); the user rule for every
   transport; no password rule; the user and password in the refusal's data, or the address in its message (by the
   unit and the project test); url-parts not splitting the userinfo (by the url and the check tests); no `:password`;
   a split that drops an empty password (by the url and the check tests).
6. On the JVM, the three `fix-target` namespaces with `*warn-on-reflection*` on and no warning in them: six passes in
   one JVM, each even pass in reverse order, 138 tests, 1518 assertions, 0 failures, 0 errors. The new unit test's
   best warm pass was 1 ms. The new project test's was 87 ms; it builds real repositories, as the other tests of its
   project namespace do, and stays with them.

## Size

54 reportable lines (13 source, 41 test), counted from main, in one commit, and this doc.

## Deployment Plan

No migration. Nothing calls `fix-target/check` yet; the gate in #3701 is its first caller.

## Security Considerations

The refusal names no part of the address: not the user, the password or the host.

## Related Issues/PRs

Part of the stack that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget. It
builds on the address check (#3630, #3679, #3693), merged. Independent of #3701: the two merge cleanly.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
