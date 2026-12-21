<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(cli): mf update

## Layer

Infrastructure and adapter: the GitHub lookup, the download and jar swap, and the `mf update` command that uses them.

## Depends on

- #3082 (pure rules for the mf update check): open. This branch is stacked on it.

## Overview

Before: to get a new release, a user had to know one existed and repeat the install steps by hand, or remember the
package manager's upgrade command.

After: `mf update` brings the install up to the latest release.

- **Homebrew or Scoop:** it runs `brew upgrade miniforge` or `scoop update miniforge` and exits with its code.
- **Direct download:** it reads the latest release from GitHub, downloads the jar for this platform and its `.sha256`
  beside the installed jar, and swaps it in only when the digest matches. The old jar is kept as
  `miniforge.jar.previous`, and `mf update --rollback` moves it back.
- **Source checkout:** it says to update with `git pull`.
- **Local build:** a jar built without a release version, such as `bb install:local` makes, is not replaced. It says
  to rebuild from source.

## Motivation

With a release on every green merge (#3081), installs fall behind fast. Agent-centric CLIs update themselves with one
command. This is that command. The once-a-day notice that points at it comes in the next PR.

## Changes in Detail

1. **`ai.miniforge.cli.update.assets` (pure):** finds an asset's download URL in a release, reads the digest a
   `.sha256` file publishes, names the paths beside the jar (`.previous`, `.download`), and builds the download plan,
   which is nil when the release lacks the jar or its checksum.
2. **`ai.miniforge.cli.update.install` (I/O):**
   - `fetch-latest-release` reads GitHub's `releases/latest` and returns nil on any failure, so the caller can say it
     could not check.
   - `download!` streams a URL to a file. `sha256-hex` hashes a file.
   - `replace-jar!` downloads both files, compares digests, copies the current jar to `.previous`, and moves the new
     jar into place with an atomic move on the same filesystem. On a mismatch the jar is untouched. The downloads are
     removed either way.
   - `rollback!` moves `.previous` back. `run-command!` runs a package manager on the user's terminal and reports 127
     when it is not installed.
3. **`ai.miniforge.cli.main.commands.update` (adapter):** picks the path from the install method that #3082 derives
   from the jar's location, and prints one line per outcome from the message catalog. Failures exit 1, and a package
   manager's failure exits with its code.
4. **Wiring:** `update` in the dispatch table with a `--rollback` flag, the help text and the `:update/*` messages.

## Behavior Changes

- New command `mf update` (and `mf update --rollback`). Nothing else changes; no command checks for updates yet.

## Known Limits

- Windows direct installs are not handled: the release has no direct-install asset for Windows, and Windows installs
  through Scoop.
- Rollback keeps one earlier version. Homebrew and Scoop keep their own, so `--rollback` points users there.

## Testing Plan

- `assets_test.clj` and `install_test.clj`: run under Babashka here, 7 tests and 26 assertions. They cover the digest
  format, a matching swap that keeps the old jar, a mismatch that leaves the jar alone, cleanup, rollback and a missing
  program.
- `update_test.clj`: stubs the install lookup, GitHub and the file swap, and covers each install method, an up-to-date
  install, a local build, no platform asset, no answer from GitHub, a bad checksum and both rollback outcomes. It needs
  the CLI's Clojars dependencies, which this environment cannot reach, so CI runs it.
- clj-kondo: no findings. The message catalog parses as EDN.
- Commits carry the documented hook-bypass block (Clojars unreachable). CI runs the full suite.

## Deployment Plan

Ships in the next release. Existing installs get `mf update` when they next upgrade the usual way.

## Related Issues/PRs

- #3081: release every green push to `main`.
- #3082: the rules this command uses.
- Next: a once-a-day notice that a newer release exists, pointing at `mf update`.

## Checklist

- [x] Tests ship with the code
- [x] Stratum metadata and Layer headings on every def
- [x] User-facing text in the message catalog
- [x] Under 600 reportable lines
