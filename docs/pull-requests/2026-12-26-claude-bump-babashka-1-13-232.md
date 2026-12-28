<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: pin Babashka 1.13.232

## Overview

`.github/tool-versions.json` pins Babashka 1.13.232, the newest release (2026-12-16), with
the SHA-256 of its Linux and Windows archives. It pinned 1.13.229.

## Motivation

Every workflow job that installs Babashka reads the pin, except CI's minimum-version job,
which reads `bb.edn`. The release workflow checks the two archives against the pinned
hashes. Releases 1.13.230 to 1.13.232 speed up the interpreter, and 1.13.232 bumps
`tools.deps`.

## Layer

Infrastructure: CI tool pins.

## Changes in Detail

1. `babashka` goes from 1.13.229 to 1.13.232.
2. `babashka-linux-amd64-static-sha256` is the hash of
   `babashka-1.13.232-linux-amd64-static.tar.gz`, the archive the release workflow unpacks.
3. `babashka-windows-amd64-sha256` is the hash of `babashka-1.13.232-windows-amd64.zip`, the
   archive the release workflow's Windows install unpacks.

## Behaviour changes in Babashka since 1.13.229

1.13.231 makes some code fail that used to run:

- `recur` outside tail position, and invalid fn arities, are compile errors, as in Clojure.
- `into-array` without a type throws on mixed element types. Every `into-array` call in the
  repository names its type.
- Calling a `deftype` or `defrecord` that does not implement `IFn` throws
  `ClassCastException`.
- A Java predicate such as `.removeIf` throws when the fn returns a non-boolean. No code that
  Babashka loads calls one.

The checks below load every bb task's entry namespaces and run the Babashka test suite on
1.13.232; none of them hits these errors.

## Testing Plan

1. The 1.13.229 archives, downloaded from the release page, hash to the old pins, so the
   pins cover the same files. The 1.13.232 hashes match the `.sha256` files published with
   the release.
2. On Babashka 1.13.232, from this branch:
   - `bb check:bb-classpaths` passes (7 s);
   - `bb test:graalvm` runs 56 tests with 2146 assertions, 0 failures;
   - `bb test:stratum-lint-files` runs 6 tests with 15 assertions, 0 failures;
   - `bb miniforge --help` prints the help.
3. CI runs every Babashka job on the new pin. Its minimum-version job still runs on the
   Babashka that `bb.edn`'s `:min-bb-version` names. The macOS storage workflow runs on this
   PR too, because it fires on changes to `.github/tool-versions.json`.

## Deployment Plan

Merge to main. Machines that install Babashka themselves keep their version. Babashka
1.13.232 is in the `borkdude/brew` tap and the `scoop-clojure` bucket.
