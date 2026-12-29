<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the address a fix loop git command reaches the PR repository at

## Overview

Adds `fix-target/check`, which takes the PR repository's URL from trusted data and a worktree's parsed git config
listing, and returns the address a git command that reaches that repository runs against, or refuses it. Part of
the stack that replaces PR #2263. It is stacked on #3626 (`fix/pr-fix-helper-allowlist`), whose listing it reads,
which follows #3624 (`fix/pr-fix-helper-paths`, merged); #3626 is not merged yet, and this PR merges after it. It adds
no caller: a later PR of this stack builds the fix loop's git options and runs `check` before each such command.

## Motivation

git rewrites a URL on its command line by the config's url rules (`url.<base>.insteadOf`, `pushInsteadOf`), and
reads a remote configured under that URL's name in place of the URL. A fix loop git command that reaches the PR
repository needs an address of that repository, over a transport git runs itself, that the config does not rewrite
again.

## Changes in Detail

1. `config/pr-lifecycle/fix-target.edn` (new): the transports with their default ports, https 443 and ssh 22, and
   the http variables those commands may read: postBuffer, lowSpeedLimit, lowSpeedTime, maxRequests, minSessions,
   version and emptyAuth.
2. `fix-target-rules` (new): `TargetRules`, a closed malli schema for that file, and `rules`, the file checked
   against it when the namespace loads. A bad file throws. A key the file leaves out takes its named default:
   `default-schemes`, https 443 and ssh 22, and `default-http-variables`, none.
3. `fix-target-url` (new):
   1. `url-parts`: the transport, lowercase host, port and path of an https:// or ssh:// URL or an scp-like
      `[user@]host:path`; the path of a path, on Windows also of a drive path such as `C:/srv/r`, which git reads as
      a path there and as scp-like elsewhere (`branch-rebase.remote-address/local-transport` decides); the path of a
      file:// URL whose authority is empty (a file:// URL with an
      authority has none); only the name of any other scheme or remote helper. A port keeps every digit, so one too
      large for a long is still a port, not an omitted one.
      The authority runs to the first `/` (to the `:` for scp-like). One that holds a `?`, `#`, backslash or a
      character outside printable ASCII, or a `[` or `]` before an `@`, names no host, nor does an https:// or ssh:// one
      with two `@` or a `%`. git's ssh transport reads an authority that starts with `[` as a bracketed host and drops
      what follows the `]`: on git 2.54, with a `GIT_SSH_COMMAND` that prints its arguments,
      `ssh://[evil.example]@github.com/o/r` and `[evil.example]@github.com:o/r` both went to `evil.example`. A
      bracketed host after a user, such as `git@[::1]:o/r`, keeps its host.
      No authority is percent-decoded: an scp-like one holding a `%` is read as written. The host is lowercased as
      ASCII, whatever the default locale. A scheme or a helper's name is kept as written: git takes https, ssh and
      file only in lowercase, and for a scheme in another case runs the remote helper `git-remote-<name>`. On git
      2.54, `SSH://` ran `git-remote-SSH` and `FILE://` ran `git-remote-FILE`; `HTTPS://` reached curl here only
      because this file system ignores case. A scheme's or helper's name starts with a letter or digit, then takes
      letters, digits, `+`, `-` and `.`, as git reads it: on git 2.54 and 2.56.1, `192.0.2.1://o/r` ran the helper
      `git-remote-192.0.2.1` and `1x::o/r` ran `git-remote-1x`.
   2. `repository`: what two addresses share when they are of one repository: the host, with a port other than the
      one the given ports name for its transport, and the path without leading or trailing slashes or a trailing
      `.git`; or a file address's path without trailing slashes, when it has a path and the path holds no `%`. A
      file address with no path, or with a `%` in its path, names no repository. The comparison is for a GitHub host,
      the PR repository's: there an ssh path with a leading `/` and one without it (`ssh://git@host/o/r`,
      `git@host:/o/r`, `git@host:o/r`) name one repository, as the https path does. A path that starts with `~` keeps
      it, so `ssh://git@host/~/o/r` is not of the repository at `o/r`.
   3. `rewrite-rules` and `rewrite`: git's rule. The longest matching prefix wins; on a tie, the base whose first
      value of that variable came first, since git groups the values by base.
   4. `fetch-url`, `pushinsteadof-url` and `push-url`: a push takes its pushInsteadOf rule when one applies, else
      the insteadOf one.
4. `fix-target` (new): `check [rules listing url direction]` gives dag/ok of the address, `push-url` of the URL for
   `:push` and `fetch-url` for `:fetch`, or dag/err `:git-target-refused`:
   1. when the address uses a transport other than https or ssh; a scheme in another case, such as `HTTPS://`, is
      another transport. A file address is allowed only when the operator's config, global or system, ends with
      protocol.file.allow `always` or `user`.
   2. when the address names a port other than the one the rules give its transport; the message names the port.
   3. when the address's authority names no host (`url-parts`); the message lists each reason, a `%` in an https:// or
      ssh:// URL and a `[` or `]` before an `@` among them.
   4. when the address holds no `/`. git looks up such an address as the name of a remote in the git directory's
      `remotes/` and `branches/` files, and reads a remote it finds there in place of the address; no config entry
      names it. On git 2.54 and 2.56.1, with `.git/remotes/x:repo.git` holding `URL: <another repository>`, `git
      ls-remote x:repo.git` listed that repository's branch.
   5. when the address is of another repository, or names none. A file address gets its own message,
      `:fix/target-file-elsewhere`, which names the forms it covers, `file::` among them; any other names the
      address's host.
   6. when the url rules would rewrite the address again: `fetch-url` of it, and for a push `push-url` of it too,
      must be the address itself, since git rewrites a URL on its command line and a push's negotiation fetch
      rewrites the push address.
   7. when the listing has entries it refuses, each named by key, scope and origin, values left out. A key is named
      without the user and password a URL in it can hold, by `checkout-config/without-userinfo`, which this PR makes
      public:
      1. a key of the remote named by the address, `remote.<address>.<variable>`;
      2. `remotes.<address>`, a group of remotes named by the address, as `origin-config` refuses `remotes.origin`.
         git documents `remotes.<group>`, and `git fetch <name>` fetches that group's remotes when the key is set.
         On git 2.54, a group of two or more remotes sent `git fetch <address>` to them and a group of one to the
         address, a refspec stopped the fetch, and a push went to the address. On git 2.56.1, `git push <address>`
         went to the group's remotes, with one listed or two, and with a refspec;
      3. `extensions.partialClone`, or a `remote.<name>.promisor` git reads as true;
      4. an `http.<variable>` or `http.<url>.<variable>` setting whose variable the rules do not list. This refuses
         proxies, `curloptResolve`, the TLS and client certificate settings, `cookieFile`, `followRedirects` and
         `extraHeader`, including the `http.<url>.extraheader` that actions/checkout writes, until an operator
         approves one; a later PR of this stack adds that approval.
5. `config/pr-lifecycle/messages/system.edn`: the refusal and each reason's message, `:fix/target-remote-group`,
   `:fix/target-file-elsewhere` and `:fix/target-no-slash` among them.

## Testing Plan

1. `fix-target-url-test`:
   1. `test-an-address-is-read-as-git-reads-it`: 19 addresses: https with user, port and an uppercase host; `HTTPS://`
      and `Ssh://`, whose scheme is kept as written; ssh with a port, and with one too large for a long; scp-like with a
      name, a bracketed host and an IPv4 host; a file URL, one with an authority and an empty one; absolute and relative
      paths; a remote helper, and `1x::o/r` and `192.0.2.1://o/r`, a helper and a scheme named from a digit; http and
      git+ssh; and `git@[::1]:o/r` and `ssh://git@[::1]:22/o/r`, a bracketed host after a user.
   2. `test-an-authority-git-and-curl-read-apart-names-no-host`: https, ssh:// and scp-like authorities holding a
      `?`, `#`, backslash, space or control character, a Kelvin sign, a dotted capital I or a no-break space in the
      host or the user, or two `@`, give no host. So do ssh:// authorities holding a percent-encoded `/` (`%2F` and
      `%2f`), `@`, `:`, `[` or `]` in the user or the host, and https:// ones holding `%3F` or `%2F` in the user.
      So do https, ssh:// and scp-like authorities with a `[` or `]` before the `@`, such as
      `ssh://[evil.example]@github.com/o/r`, `[evil.example]@github.com:o/r` and `x[evil.example]@github.com:o/r`.
      An scp-like authority holding `%2F` gives the host after the `@`.
   3. `test-a-drive-path-is-a-path-only-on-windows` (new): with `fs/windows?` redefined, `C:/srv/r` is a file path on
      Windows and an ssh address of host `c` elsewhere.
   4. `test-uppercase-ascii-parses-alike-in-every-default-locale`: under a tr-TR default locale, an uppercase https
      and scp-like host is lowercased as ASCII, and a `FILE://` scheme and a helper's name are kept as written. The
      test sets the default locale and restores it before it returns; clojure.test runs one test at a time.
   5. `test-two-addresses-are-of-one-repository-when-host-and-path-match`: https, ssh and scp-like forms of one
      repository, `git@github.com:/o/r` among them; another path or host, and an ssh path holding `%2F`; file addresses;
      a file URL with an authority, an empty one, a file URL or path holding a `%`, `file::/srv/r` and parts with no
      path, which name none; a helper's; the transport's own port named, and another port.
   6. `test-the-longest-prefix-rule-applies-and-the-first-base-wins-a-tie`: the longest prefix, a tie between bases
      settled by the first base, a dotted base, no match, a key without a value.
   7. `test-a-push-takes-its-pushinsteadof-rule-before-the-insteadof-one`.
2. `fix-target-test`:
   1. `test-the-address-rules-file-is-checked-against-its-schema`: the shipped file loads; 5 malformed variants throw.
   2. `test-an-address-the-url-rules-keep-on-the-pr-repository-is-allowed`: no rule; a pushInsteadOf rule from https
      to the repository's ssh address, which a push takes and a fetch does not; ssh on port 22.
   3. `test-an-address-of-another-transport-repository-or-port-is-refused`: http, a remote helper, `1x::`, `HTTPS://`
      and `SSH://`, another host, another repository, `ssh://git@github.com/~/o/r` and `git@github.com:~/o/r`, ports
      2222 (named in the message), 8443 and 9223372036854775808, ssh.github.com:443 and ssh.github.com, authorities
      holding a `?`, `#` or backslash before the host or a Kelvin sign in it, ssh authorities holding `%2F` or `%2f`
      before the `@`, `ssh://[evil.example]@github.com/` and `[evil.example]@github.com:`, an address with no host;
      another repository's message names its host; `192.0.2.1://o/r` for a PR repository on `https://192.0.2.1/o/r`,
      refused for its transport.
   4. `test-the-no-host-message-names-each-reason-an-authority-names-no-host` (new): for `ssh://a%40b@github.com/`
      and `ssh://[evil.example]@github.com/`, the message names a `%` in an https:// or ssh:// URL and a `[` or `]`
      before an `@`.
   5. `test-an-address-with-no-slash-is-refused`: a fetch and a push rewritten to `git.example:repo.git`, with a
      message naming the `remotes/` and `branches/` files; `git.example:/repo.git` passes.
   6. `test-a-file-address-is-allowed-only-on-the-operators-protocol-file-allow`: none, local, global, system, and a
      later `never` in global config; with `always` in global config, `FILE:///srv/r` is refused for its transport,
      and `file://localhost/srv/r`, `file:///srv/r%72` and `file::/srv/r` as another repository, with the file
      address's message, which names `file::` and no host. On Windows (`fs/windows?` redefined), the drive path
      `C:/srv/r`, and a pushInsteadOf rule that turns `ssh://c/srv/r` into it, are refused for their transport.
   7. `test-an-address-the-url-rules-would-rewrite-again-is-refused`: an insteadOf rule on the address for a fetch
      and a push; a pushInsteadOf rule on the address for a push only.
   8. `test-a-listing-that-names-the-address-as-a-remote-is-refused`: url and vcs keys, and a group named by the
      address for a fetch and a push; another remote, a longer name, `remotes.origin` and a group of a longer name
      pass; the pushed address's name for a push.
   9. `test-a-partial-clone-is-refused-naming-the-key`: extensions.partialclone; promisor true, 1 and set without a
      value; false and 0 pass.
   10. `test-an-http-setting-off-the-allowlist-is-refused-in-any-subsection`: allowed settings plain and under a url; 10
       refused settings, each named with scope and origin and no value; a refused key whose URL holds a user and
       password is named without them in the message and in `:refused`, and the password is nowhere in the result.
3. `fix-target-integration-test` (miniforge project, real git):
   1. `test-the-url-rules-give-the-address-git-reports`: for the longest of two prefixes, a tie between bases, a
      pushInsteadOf beside an insteadOf rule, and a rule in an included file, `fetch-url` equals `git ls-remote
      --get-url` and `push-url` equals `git remote get-url --push`, from the listing git prints.
   2. `test-a-refused-address-is-one-git-would-not-use-as-given`: the push refused as rewritten again is one git
      rewrites again; the URL refused for a remote named by it is one whose `ls-remote --get-url` gives that
      remote's url; the address with no `/` refused is one whose `ls-remote` lists the repository a `remotes/` file
      of that name gives, with no ssh run.
4. Under babashka: the two component namespaces, 17 tests, 170 assertions passed; the project namespace, 2 tests, 19
   assertions passed.
5. Under babashka, 82 mutants, all killed, with the restored namespaces' tests passing: a tie given to the last base,
   the first prefix taken over a longer one, rules not grouped by base, a push without a pushInsteadOf rule not taking
   insteadOf, a push reading insteadOf rules as its own, a host's case kept, an scp-like address read as a path, a
   remote helper not recognised, a trailing `.git`, a leading slash or a file path's trailing slash kept, each refusal
   dropped, a local or the first operator protocol.file.allow counted, a push given the fetch address, a remote of a
   longer name refused, a false or 0 promisor refused, a promisor set without a value accepted, every http setting
   refused, an http variable read after the first dot, each schema constraint loosened, a left-out key given no default,
   a default that allows an http setting, an authority's characters left unchecked for a :// address and for an scp-like
   one, a `?` and `#` allowed, a backslash allowed, a user that holds an `@`, the port left out of the repository, the
   transport's own port counted, the hostless refusal dropped, the repository compared before the port, each of the four
   lowercasings done in the default locale, and the :// and scp-like authority checks, and the address check's, narrowed
   to whitespace and control characters, a `%` allowed in a :// authority, which fails the parser's and the check's
   tests, and then: a group named by the address allowed, every `remotes.` key refused, a refused key named with its
   user and password, a helper's name lowercased, a scheme lowercased (killed by the parser's tests and by the check's
   for `HTTPS://`, `SSH://` and `FILE://`), a file URL with an authority given its path, a file path holding a `%`
   naming a repository, and a file address with no path given one, each killed by the parser's tests and the check's;
   then a file address given the host message, and every address given the file message; then the refusal of an address
   with no `/` dropped (killed by the unit test and the project test), a helper's name and a scheme each read from a
   letter only (each killed by the parser's tests and the check's), a leading `~/` stripped from a path, and the file
   message without `file::`; then a port read as a long, killed by the parser's test and the check's; then a `[` or `]`
   before an `@` allowed in a :// authority and in an scp-like one (each killed by the parser's tests and the check's),
   and any bracket refused in each (killed by the `[::1]` rows); then a drive path read as scp-like on Windows, killed
   by the parser's test and the check's; then the no-host message without the `%` reason, and without the bracketed user
   part.
6. On the JVM, at 00f6664b16, before the no-host message row, the two component namespaces, `*warn-on-reflection*` on
   and no warning in the new namespaces: 16 tests, 166 assertions, 0 failures, 0 errors. Six passes in one JVM, each
   even pass in reverse order: 96 tests, 996 assertions. Every best warm pass took 1 ms or less; the slowest first pass
   was 15 ms (`test-the-address-rules-file-is-checked-against-its-schema`). The project namespace's two tests took 257
   ms and 249 ms at their best warm pass, over the 100 ms a brick test may take: 2 tests, 19 assertions on the first
   pass, 12 tests and 114 assertions in all, 0 failures, 0 errors.

## Size

633 reportable lines, 33 over the 600-line budget: 280 source, 353 test, counted from #3626's head
(`fix/pr-fix-helper-allowlist`, f74d830fbd). Nineteen commits change code, of 166 lines (the rules file, its schema and
`fix-target-url`), 190 (`fix-target`, its messages and its address tests), 86 (the listing-entry tests and the project
test), 22 (the rules' named defaults), 77 (an authority that names no host, and the port in what two addresses share),
50 (an authority outside printable ASCII, and ASCII lowercasing), 35 (a :// address whose authority holds a `%` names no
host), 21 (a group of remotes named by the address), 16 (a refused key named without the user and password in its URL),
37 (a scheme or helper name kept in its case), 34 (a file address names a repository only by a path without `%`), 16 (a
file address of another repository has its own message), 34 (an address with no `/` is refused), 17 (a scheme or helper
name from a digit), 15 (the comparison is for a GitHub host), 3 (the file message names `file::`), 11 (a port too large
for a long is still a port), 40 (a bracketed user part names no host) 26 (a drive path is a path on Windows) and 7 (the
no-host message names a `%` and a bracketed user). Later commits change lines earlier ones wrote, so the total is less
than the sum. The merges and the doc-only commits add none.

MINIFORGE_PR_BUDGET_OVERRIDE: the lines past 600 fix confirmed review findings on this PR: an explicit port too large
for a long that the check read as no port, an authority with a bracketed user read by its host after the `@`, and a
Windows drive path read as an ssh address, and a no-host message that named neither. This PR adds the code with those
defects, so the fixes belong in it.

## Deployment Plan

No migration. Nothing calls `check` yet.

## Security Considerations

`check` runs no git: it reads only the listing it is given. Refusals name keys, without the user and password a
URL in a key can hold, scopes and origins, and never values, and the address messages name a transport, host or
port, never a URL, so a credential in a value or a URL does not reach a log.

## Related Issues/PRs

Part of the stack that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
Stacked on #3626 (`fix/pr-fix-helper-allowlist`), which follows #3624 (`fix/pr-fix-helper-paths`) and #3623
(`fix/pr-fix-command-config-keys`), both merged. This PR merges after #3626.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
